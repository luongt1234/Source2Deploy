package com.source2deploy.analyzerservice.infrastructure.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.analyzerservice.domain.exception.AnalysisContractMismatchException;
import com.source2deploy.analyzerservice.domain.model.AnalysisJob;
import com.source2deploy.analyzerservice.domain.model.AnalysisResult;
import com.source2deploy.analyzerservice.domain.model.AnalysisSignal;
import com.source2deploy.analyzerservice.domain.model.AnalysisSourceType;
import com.source2deploy.analyzerservice.domain.model.AnalysisStatus;
import com.source2deploy.analyzerservice.domain.model.BuildPlan;
import com.source2deploy.analyzerservice.domain.model.CandidateApplication;
import com.source2deploy.analyzerservice.domain.repository.AnalysisJobRepository;
import com.source2deploy.analyzerservice.infrastructure.persistence.entity.AnalysisJobJpaEntity;
import com.source2deploy.analyzerservice.infrastructure.persistence.repository.SpringDataAnalysisJobRepository;
import com.source2deploy.common.persistence.TransactionPort;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

@Component
public class AnalysisJobPersistenceAdapter implements AnalysisJobRepository {

    private static final TypeReference<List<AnalysisSignal>> SIGNALS_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<String>> STRINGS_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<CandidateApplication>> CANDIDATES_TYPE = new TypeReference<>() {};

    private final SpringDataAnalysisJobRepository springDataRepository;
    private final TransactionPort transactionPort;
    private final ObjectMapper objectMapper;

    public AnalysisJobPersistenceAdapter(SpringDataAnalysisJobRepository springDataRepository,
                                         TransactionPort transactionPort,
                                         ObjectMapper objectMapper) {
        this.springDataRepository = springDataRepository;
        this.transactionPort = transactionPort;
        this.objectMapper = objectMapper;
    }

    @Override
    public AnalysisJob save(AnalysisJob domain) {
        return transactionPort.executeInTransaction(() -> {
            AnalysisJobJpaEntity entity = springDataRepository.findById(domain.getId())
                    .orElseGet(AnalysisJobJpaEntity::new);
            applyToEntity(entity, domain);
            AnalysisJobJpaEntity saved = springDataRepository.saveAndFlush(entity);
            return toDomain(saved);
        });
    }

    @Override
    public Optional<AnalysisJob> findById(UUID id) {
        return springDataRepository.findById(id).map(this::toDomain);
    }

    @Override
    public Optional<AnalysisJob> findByDeploymentId(UUID deploymentId) {
        return springDataRepository.findByDeploymentId(deploymentId).map(this::toDomain);
    }

    @Override
    public ClaimResult claimOrGet(ClaimRequest request) {
        try {
            return transactionPort.executeInTransaction(() -> doClaimOrGet(request));
        } catch (DataIntegrityViolationException concurrentInsert) {
            return transactionPort.executeInTransaction(() -> doClaimOrGet(request));
        }
    }

    private ClaimResult doClaimOrGet(ClaimRequest request) {
        Optional<AnalysisJobJpaEntity> existingOpt = springDataRepository.findById(request.jobId());
        if (existingOpt.isEmpty()) {
            AnalysisJobJpaEntity entity = new AnalysisJobJpaEntity();
            entity.setId(request.jobId());
            entity.setDeploymentId(request.deploymentId());
            entity.setStageExecutionId(request.stageExecutionId());
            entity.setProjectId(request.projectId());
            entity.setSourceSnapshotId(request.sourceSnapshotId());
            entity.setSourceType(request.sourceType() != null ? request.sourceType().name() : AnalysisSourceType.PIPELINE.name());
            entity.setRepositoryUrl(request.repositoryUrl());
            entity.setBranch(request.branch());
            entity.setCommitHash(request.commitHash());
            entity.setStoragePath(request.storagePath());
            entity.setRequestedAppRoot(request.requestedAppRoot());
            entity.setStatus(AnalysisStatus.ANALYZING.name());
            entity.setOwnerId(request.ownerId());
            entity.setClaimToken(request.claimToken());
            entity.setLeaseExpiresAt(request.leaseExpiresAt());
            entity.setCreatedAt(request.now());
            entity.setUpdatedAt(request.now());
            AnalysisJobJpaEntity saved = springDataRepository.saveAndFlush(entity);
            return new ClaimResult(ClaimOutcome.CLAIMED, toDomain(saved));
        }

        AnalysisJobJpaEntity existing = existingOpt.get();
        verifyContractMatch(existing, request);

        AnalysisStatus status = AnalysisStatus.fromString(existing.getStatus());
        if (status.isTerminal()) {
            return new ClaimResult(ClaimOutcome.ALREADY_TERMINAL, toDomain(existing));
        }

        if (status == AnalysisStatus.ANALYZING
                && existing.getLeaseExpiresAt() != null
                && existing.getLeaseExpiresAt().isAfter(request.now())) {
            return new ClaimResult(ClaimOutcome.IN_PROGRESS_BY_OTHER, toDomain(existing));
        }

        int updated = springDataRepository.reclaimExpiredLease(
                request.jobId(),
                request.ownerId(),
                request.claimToken(),
                request.leaseExpiresAt(),
                request.now()
        );
        AnalysisJobJpaEntity refreshed = springDataRepository.findById(request.jobId()).orElseThrow();
        if (updated == 1) {
            return new ClaimResult(ClaimOutcome.CLAIMED, toDomain(refreshed));
        }
        AnalysisStatus refreshedStatus = AnalysisStatus.fromString(refreshed.getStatus());
        return new ClaimResult(
                refreshedStatus.isTerminal() ? ClaimOutcome.ALREADY_TERMINAL : ClaimOutcome.IN_PROGRESS_BY_OTHER,
                toDomain(refreshed)
        );
    }

    @Override
    public Optional<AnalysisJob> commitCompleted(UUID jobId,
                                                 UUID claimToken,
                                                 AnalysisResult result,
                                                 UUID terminalEventId,
                                                 Instant completedAt) {
        return transactionPort.executeInTransaction(() -> {
            AnalysisJobJpaEntity entity = springDataRepository.findById(jobId).orElse(null);
            if (entity == null
                    || !AnalysisStatus.ANALYZING.name().equals(entity.getStatus())
                    || !Objects.equals(entity.getClaimToken(), claimToken)) {
                return Optional.empty();
            }
            entity.setStatus(AnalysisStatus.COMPLETED.name());
            entity.setDetectedLanguage(result.detectedLanguage());
            entity.setDetectedFramework(result.detectedFramework());
            entity.setRuntimeVersion(result.runtimeVersion());
            entity.setBuildTool(result.buildTool());
            entity.setPort(result.port());
            entity.setDockerfilePath(result.dockerfilePath());
            entity.setAppRoot(result.appRoot());
            entity.setConfidenceScore(result.confidenceScore());
            entity.setBuildPlanJson(writeJson(result.buildPlan()));
            entity.setSignalsJson(writeJson(result.signals()));
            entity.setWarningsJson(writeJson(result.warnings()));
            entity.setCandidatesJson(writeJson(result.candidates()));
            entity.setErrorCode(null);
            entity.setErrorMessage(null);
            entity.setLeaseExpiresAt(null);
            entity.setTerminalEventId(terminalEventId);
            entity.setCompletedAt(completedAt);
            entity.setUpdatedAt(completedAt);
            return Optional.of(toDomain(springDataRepository.saveAndFlush(entity)));
        });
    }

    @Override
    public Optional<AnalysisJob> commitFailed(UUID jobId,
                                              UUID claimToken,
                                              String errorCode,
                                              String errorMessage,
                                              List<AnalysisSignal> signals,
                                              List<String> warnings,
                                              List<CandidateApplication> candidates,
                                              UUID terminalEventId,
                                              Instant completedAt) {
        return transactionPort.executeInTransaction(() -> {
            AnalysisJobJpaEntity entity = springDataRepository.findById(jobId).orElse(null);
            if (entity == null
                    || !AnalysisStatus.ANALYZING.name().equals(entity.getStatus())
                    || !Objects.equals(entity.getClaimToken(), claimToken)) {
                return Optional.empty();
            }
            entity.setStatus(AnalysisStatus.FAILED.name());
            entity.setErrorCode(errorCode);
            entity.setErrorMessage(errorMessage);
            entity.setSignalsJson(writeJson(signals));
            entity.setWarningsJson(writeJson(warnings));
            entity.setCandidatesJson(writeJson(candidates));
            entity.setLeaseExpiresAt(null);
            entity.setTerminalEventId(terminalEventId);
            entity.setCompletedAt(completedAt);
            entity.setUpdatedAt(completedAt);
            return Optional.of(toDomain(springDataRepository.saveAndFlush(entity)));
        });
    }

    @Override
    public boolean renewLease(UUID jobId, UUID claimToken, Instant newLeaseExpiresAt) {
        return transactionPort.executeInTransaction(() ->
                springDataRepository.renewLease(jobId, claimToken, newLeaseExpiresAt, Instant.now()) == 1
        );
    }

    private void verifyContractMatch(AnalysisJobJpaEntity existing, ClaimRequest request) {
        if (!Objects.equals(existing.getProjectId(), request.projectId())) {
            throw new AnalysisContractMismatchException(
                    "Command " + request.jobId() + " already exists for a different projectId");
        }
        if (existing.getSourceSnapshotId() != null && request.sourceSnapshotId() != null
                && !Objects.equals(existing.getSourceSnapshotId(), request.sourceSnapshotId())) {
            throw new AnalysisContractMismatchException(
                    "Command " + request.jobId() + " already exists for a different sourceSnapshotId");
        }
        if (existing.getStageExecutionId() != null && request.stageExecutionId() != null
                && !Objects.equals(existing.getStageExecutionId(), request.stageExecutionId())) {
            throw new AnalysisContractMismatchException(
                    "Command " + request.jobId() + " already exists for a different stageExecutionId");
        }
        if (existing.getStoragePath() != null && request.storagePath() != null
                && !Objects.equals(existing.getStoragePath(), request.storagePath())) {
            throw new AnalysisContractMismatchException(
                    "Command " + request.jobId() + " already exists for a different storagePath");
        }
        if (existing.getRequestedAppRoot() != null && request.requestedAppRoot() != null
                && !Objects.equals(existing.getRequestedAppRoot(), request.requestedAppRoot())) {
            throw new AnalysisContractMismatchException(
                    "Command " + request.jobId() + " already exists for a different requestedAppRoot");
        }
    }

    private void applyToEntity(AnalysisJobJpaEntity entity, AnalysisJob domain) {
        AnalysisResult res = domain.getResult();
        entity.setId(domain.getId());
        entity.setDeploymentId(domain.getDeploymentId());
        entity.setStageExecutionId(domain.getStageExecutionId());
        entity.setProjectId(domain.getProjectId());
        entity.setSourceSnapshotId(domain.getSourceSnapshotId());
        entity.setSourceType(domain.getSourceType().name());
        entity.setRepositoryUrl(domain.getRepositoryUrl());
        entity.setBranch(domain.getBranch());
        entity.setCommitHash(domain.getCommitHash());
        entity.setStoragePath(domain.getStoragePath());
        entity.setRequestedAppRoot(domain.getRequestedAppRoot());
        entity.setStatus(domain.getStatus());
        if (res != null) {
            entity.setDetectedLanguage(res.detectedLanguage());
            entity.setDetectedFramework(res.detectedFramework());
            entity.setRuntimeVersion(res.runtimeVersion());
            entity.setBuildTool(res.buildTool());
            entity.setPort(res.port());
            entity.setDockerfilePath(res.dockerfilePath());
            entity.setAppRoot(res.appRoot());
            entity.setConfidenceScore(res.confidenceScore());
            entity.setBuildPlanJson(writeJson(res.buildPlan()));
            entity.setSignalsJson(writeJson(res.signals()));
            entity.setWarningsJson(writeJson(res.warnings()));
            entity.setCandidatesJson(writeJson(res.candidates()));
        } else {
            entity.setSignalsJson(writeJson(domain.getFailureSignals()));
            entity.setWarningsJson(writeJson(domain.getFailureWarnings()));
            entity.setCandidatesJson(writeJson(domain.getFailureCandidates()));
        }
        entity.setErrorCode(domain.getErrorCode());
        entity.setErrorMessage(domain.getErrorMessage());
        entity.setOwnerId(domain.getOwnerId());
        entity.setLeaseExpiresAt(domain.getLeaseExpiresAt());
        entity.setClaimToken(domain.getClaimToken());
        entity.setTerminalEventId(domain.getTerminalEventId());
        entity.setCompletedAt(domain.getCompletedAt());
        entity.setCreatedAt(domain.getCreatedAt());
        entity.setUpdatedAt(domain.getUpdatedAt());
        if (entity.getVersion() == null && domain.getVersion() != null) {
            entity.setVersion(domain.getVersion());
        }
    }

    private AnalysisJob toDomain(AnalysisJobJpaEntity entity) {
        List<AnalysisSignal> signals = readJson(entity.getSignalsJson(), SIGNALS_TYPE, List.of());
        List<String> warnings = readJson(entity.getWarningsJson(), STRINGS_TYPE, List.of());
        List<CandidateApplication> candidates = readJson(entity.getCandidatesJson(), CANDIDATES_TYPE, List.of());
        BuildPlan buildPlan = readJson(entity.getBuildPlanJson(), BuildPlan.class, null);

        AnalysisResult res = null;
        if (entity.getDetectedLanguage() != null || buildPlan != null) {
            res = new AnalysisResult(
                    entity.getDetectedLanguage(),
                    entity.getDetectedFramework(),
                    entity.getRuntimeVersion(),
                    entity.getBuildTool(),
                    entity.getPort() != null ? entity.getPort() : 8080,
                    entity.getDockerfilePath(),
                    entity.getAppRoot() != null ? entity.getAppRoot() : ".",
                    buildPlan,
                    entity.getConfidenceScore(),
                    signals,
                    warnings,
                    candidates
            );
        }

        return new AnalysisJob(
                entity.getId(),
                entity.getDeploymentId(),
                entity.getStageExecutionId(),
                entity.getProjectId(),
                entity.getSourceSnapshotId(),
                AnalysisSourceType.fromString(entity.getSourceType()),
                entity.getRepositoryUrl(),
                entity.getBranch(),
                entity.getCommitHash(),
                entity.getStoragePath(),
                entity.getRequestedAppRoot(),
                AnalysisStatus.fromString(entity.getStatus()),
                res,
                entity.getErrorCode(),
                entity.getErrorMessage(),
                res == null ? signals : List.of(),
                res == null ? warnings : List.of(),
                res == null ? candidates : List.of(),
                entity.getOwnerId(),
                entity.getLeaseExpiresAt(),
                entity.getClaimToken(),
                entity.getTerminalEventId(),
                entity.getCompletedAt(),
                entity.getCreatedAt(),
                entity.getUpdatedAt(),
                entity.getVersion()
        );
    }

    private String writeJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize analysis metadata JSON", ex);
        }
    }

    private <T> T readJson(String json, Class<T> type, T fallback) {
        if (json == null || json.isBlank()) {
            return fallback;
        }
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException ex) {
            return fallback;
        }
    }

    private <T> T readJson(String json, TypeReference<T> type, T fallback) {
        if (json == null || json.isBlank()) {
            return fallback;
        }
        try {
            return objectMapper.readValue(json, type);
        } catch (JsonProcessingException ex) {
            return fallback;
        }
    }
}
