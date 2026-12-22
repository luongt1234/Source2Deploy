package com.source2deploy.analyzerservice.application.service;

import com.source2deploy.analyzerservice.application.port.output.AnalysisEventPublisherPort;
import com.source2deploy.analyzerservice.application.port.output.SourceArtifactReaderPort;
import com.source2deploy.analyzerservice.domain.detector.ProjectAnalysisEngine;
import com.source2deploy.analyzerservice.domain.exception.AnalysisJobNotFoundException;
import com.source2deploy.analyzerservice.domain.exception.ArtifactReadException;
import com.source2deploy.analyzerservice.domain.model.AnalysisJob;
import com.source2deploy.analyzerservice.domain.model.AnalysisSourceType;
import com.source2deploy.analyzerservice.domain.model.AnalysisStatus;
import com.source2deploy.analyzerservice.domain.repository.AnalysisJobRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Orchestrates source snapshot analysis with atomic DB claim/lease, replay-safe terminal events,
 * bounded transient storage retries, and strict separation between pipeline and manual jobs.
 */
public class AnalysisApplicationService {

    private static final Logger log = LoggerFactory.getLogger(AnalysisApplicationService.class);

    private final AnalysisJobRepository repository;
    private final AnalysisEventPublisherPort publisher;
    private final SourceArtifactReaderPort artifactReader;
    private final ProjectAnalysisEngine analysisEngine;
    private final String workerId;
    private final Duration leaseDuration;
    private final int maxStorageRetries;
    private final Clock clock;

    public AnalysisApplicationService(AnalysisJobRepository repository,
                                      AnalysisEventPublisherPort publisher,
                                      SourceArtifactReaderPort artifactReader,
                                      ProjectAnalysisEngine analysisEngine,
                                      String workerId,
                                      Duration leaseDuration,
                                      int maxStorageRetries,
                                      Clock clock) {
        this.repository = repository;
        this.publisher = publisher;
        this.artifactReader = artifactReader;
        this.analysisEngine = analysisEngine;
        this.workerId = workerId != null && !workerId.isBlank() ? workerId : "analyzer-worker-" + UUID.randomUUID();
        this.leaseDuration = leaseDuration != null ? leaseDuration : Duration.ofMinutes(5);
        this.maxStorageRetries = Math.max(0, maxStorageRetries);
        this.clock = clock != null ? clock : Clock.systemUTC();
    }

    /**
     * Pipeline execution triggered by {@code AnalysisRequestedEvent}.
     */
    public AnalysisExecutionResult executePipelineAnalysis(PipelineAnalysisCommand command) {
        UUID jobId = command.commandId() != null ? command.commandId() : UUID.randomUUID();
        UUID claimToken = UUID.randomUUID();
        Instant now = clock.instant();

        AnalysisJobRepository.ClaimResult claim = repository.claimOrGet(new AnalysisJobRepository.ClaimRequest(
                jobId,
                command.deploymentId(),
                command.stageExecutionId(),
                command.projectId(),
                command.sourceSnapshotId(),
                AnalysisSourceType.PIPELINE,
                command.repositoryUrl(),
                command.branch(),
                command.commitHash(),
                command.storagePath(),
                command.appRoot(),
                workerId,
                claimToken,
                now,
                now.plus(leaseDuration)
        ));

        if (claim.outcome() == AnalysisJobRepository.ClaimOutcome.IN_PROGRESS_BY_OTHER) {
            log.info("Job {} is already claimed by {} until {}; deferring redelivery",
                    jobId, claim.job().getOwnerId(), claim.job().getLeaseExpiresAt());
            return new AnalysisExecutionResult(ExecutionDisposition.IN_PROGRESS_DEFER, claim.job());
        }

        if (claim.outcome() == AnalysisJobRepository.ClaimOutcome.ALREADY_TERMINAL) {
            log.info("Replaying terminal result for job {} status={} terminalEventId={}",
                    jobId, claim.job().getStatus(), claim.job().getTerminalEventId());
            publishTerminalForPipeline(claim.job());
            return new AnalysisExecutionResult(ExecutionDisposition.REPLAYED, claim.job());
        }

        AnalysisJob committed = runAnalysisAndCommit(claim.job(), claimToken, command.archiveChecksum(), command.sizeBytes());
        if (committed != null && committed.isTerminal()) {
            publishTerminalForPipeline(committed);
            return new AnalysisExecutionResult(ExecutionDisposition.COMPLETED, committed);
        }
        return new AnalysisExecutionResult(ExecutionDisposition.STALE_WORKER_IGNORED, claim.job());
    }

    /**
     * Manual snapshot analysis triggered via REST API. Never publishes pipeline stage events.
     */
    public AnalysisJob triggerManualAnalysis(ManualAnalysisCommand command) {
        UUID jobId = UUID.randomUUID();
        UUID claimToken = UUID.randomUUID();
        Instant now = clock.instant();

        AnalysisJobRepository.ClaimResult claim = repository.claimOrGet(new AnalysisJobRepository.ClaimRequest(
                jobId,
                command.deploymentId(),
                null,
                command.projectId(),
                command.sourceSnapshotId(),
                AnalysisSourceType.MANUAL,
                command.repositoryUrl(),
                command.branch(),
                command.commitHash(),
                command.storagePath(),
                command.appRoot(),
                workerId,
                claimToken,
                now,
                now.plus(leaseDuration)
        ));

        AnalysisJob committed = runAnalysisAndCommit(claim.job(), claimToken, null, null);
        return committed != null ? committed : claim.job();
    }

    public AnalysisJob getJobById(UUID id) {
        return repository.findById(id)
                .orElseThrow(() -> new AnalysisJobNotFoundException(id));
    }

    private AnalysisJob runAnalysisAndCommit(AnalysisJob claimedJob, UUID claimToken, String checksum, Long sizeBytes) {
        if (claimedJob.getStoragePath() == null || claimedJob.getStoragePath().isBlank()) {
            return commitFailure(claimedJob.getId(), claimToken, "SNAPSHOT_PATH_MISSING",
                    "Snapshot storagePath is missing; cannot read immutable source artifact",
                    List.of(), List.of(), List.of());
        }

        SourceArtifactReaderPort.SnapshotRef ref = new SourceArtifactReaderPort.SnapshotRef(
                claimedJob.getProjectId(),
                claimedJob.getSourceSnapshotId(),
                claimedJob.getCommitHash(),
                claimedJob.getStoragePath(), checksum, sizeBytes
        );

        int attempt = 0;
        while (true) {
            try (SourceArtifactReaderPort.ArtifactWorkspace workspace = artifactReader.open(ref)) {
                repository.renewLease(claimedJob.getId(), claimToken, clock.instant().plus(leaseDuration));
                ProjectAnalysisEngine.AnalysisOutcome outcome = analysisEngine.analyze(
                        workspace.root(),
                        claimedJob.getSourceSnapshotId(),
                        claimedJob.getRequestedAppRoot()
                );

                UUID terminalEventId = UUID.randomUUID();
                Instant finishedAt = clock.instant();
                if (outcome.success()) {
                    Optional<AnalysisJob> saved = repository.commitCompleted(
                            claimedJob.getId(), claimToken, outcome.result(), terminalEventId, finishedAt);
                    if (saved.isEmpty()) {
                        log.warn("Lost claim ownership before committing COMPLETED for job {}", claimedJob.getId());
                    }
                    return saved.orElse(null);
                } else {
                    return commitFailure(claimedJob.getId(), claimToken,
                            outcome.errorCode(), outcome.errorMessage(),
                            outcome.signals(), outcome.warnings(), outcome.candidates());
                }
            } catch (ArtifactReadException ex) {
                if (ex.isRetryable() && attempt < maxStorageRetries) {
                    attempt++;
                    log.warn("Transient artifact read error for job {} (attempt {}/{}): {}",
                            claimedJob.getId(), attempt, maxStorageRetries, ex.getMessage());
                    continue;
                }
                if (ex.isRetryable()) {
                    throw ex; // Let Kafka retry / lease expire on persistent transient infra failure
                }
                return commitFailure(claimedJob.getId(), claimToken, ex.getErrorCode(), ex.getMessage(),
                        List.of(), List.of(), List.of());
            }
        }
    }

    private AnalysisJob commitFailure(UUID jobId,
                                      UUID claimToken,
                                      String errorCode,
                                      String message,
                                      List<com.source2deploy.analyzerservice.domain.model.AnalysisSignal> signals,
                                      List<String> warnings,
                                      List<com.source2deploy.analyzerservice.domain.model.CandidateApplication> candidates) {
        Optional<AnalysisJob> saved = repository.commitFailed(
                jobId, claimToken, errorCode, message, signals, warnings, candidates,
                UUID.randomUUID(), clock.instant());
        if (saved.isEmpty()) {
            log.warn("Lost claim ownership before committing FAILED for job {}", jobId);
        }
        return saved.orElse(null);
    }

    private void publishTerminalForPipeline(AnalysisJob job) {
        if (!job.isPipelineJob()) {
            return;
        }
        if (job.getStatusEnum() == AnalysisStatus.COMPLETED) {
            publisher.publishAnalysisCompleted(job, job.getStageExecutionId(), job.getSourceSnapshotId());
        } else if (job.getStatusEnum() == AnalysisStatus.FAILED) {
            publisher.publishAnalysisFailed(job, job.getStageExecutionId(), job.getErrorCode(), job.getErrorMessage());
        }
    }

    public enum ExecutionDisposition {
        COMPLETED,
        REPLAYED,
        IN_PROGRESS_DEFER,
        STALE_WORKER_IGNORED
    }

    public record AnalysisExecutionResult(ExecutionDisposition disposition, AnalysisJob job) {}

    public record PipelineAnalysisCommand(
            UUID commandId,
            UUID deploymentId,
            UUID stageExecutionId,
            UUID projectId,
            UUID sourceSnapshotId,
            String repositoryUrl,
            String branch,
            String commitHash,
            String storagePath,
            String appRoot,
            String archiveChecksum,
            Long sizeBytes
    ) {
        public PipelineAnalysisCommand(UUID commandId,
            UUID deploymentId,
            UUID stageExecutionId,
            UUID projectId,
            UUID sourceSnapshotId,
            String repositoryUrl,
            String branch,
            String commitHash,
            String storagePath,
            String appRoot) {
            this(commandId, deploymentId, stageExecutionId, projectId, sourceSnapshotId, repositoryUrl, branch, commitHash, storagePath, appRoot, null, null);
        }
    }

    public record ManualAnalysisCommand(
            UUID deploymentId,
            UUID projectId,
            UUID sourceSnapshotId,
            String repositoryUrl,
            String branch,
            String commitHash,
            String storagePath,
            String appRoot
    ) {}
}
