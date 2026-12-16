package com.source2deploy.analyzerservice.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure Java Domain Entity - AnalysisJob aggregate root.
 */
public class AnalysisJob {

    private final UUID id;
    private final UUID deploymentId;
    private final UUID stageExecutionId;
    private final UUID projectId;
    private final UUID sourceSnapshotId;
    private final AnalysisSourceType sourceType;
    private final String repositoryUrl;
    private final String branch;
    private final String commitHash;
    private final String storagePath;
    private final String requestedAppRoot;
    private AnalysisStatus status;
    private AnalysisResult result;
    private String errorCode;
    private String errorMessage;
    private List<AnalysisSignal> failureSignals;
    private List<String> failureWarnings;
    private List<CandidateApplication> failureCandidates;
    private String ownerId;
    private Instant leaseExpiresAt;
    private UUID claimToken;
    private UUID terminalEventId;
    private Instant completedAt;
    private final Instant createdAt;
    private Instant updatedAt;
    private Long version;

    public AnalysisJob(UUID id, UUID deploymentId, UUID projectId, String status,
                       AnalysisResult result, Instant createdAt, Instant updatedAt, Long version) {
        this(id, deploymentId, null, projectId, null, AnalysisSourceType.PIPELINE,
                null, null, null, null, null,
                AnalysisStatus.fromString(status), result,
                null, null, List.of(), List.of(), List.of(),
                null, null, null, null, null,
                createdAt, updatedAt, version);
    }

    public AnalysisJob(UUID id,
                       UUID deploymentId,
                       UUID stageExecutionId,
                       UUID projectId,
                       UUID sourceSnapshotId,
                       AnalysisSourceType sourceType,
                       String repositoryUrl,
                       String branch,
                       String commitHash,
                       String storagePath,
                       String requestedAppRoot,
                       AnalysisStatus status,
                       AnalysisResult result,
                       String errorCode,
                       String errorMessage,
                       List<AnalysisSignal> failureSignals,
                       List<String> failureWarnings,
                       List<CandidateApplication> failureCandidates,
                       String ownerId,
                       Instant leaseExpiresAt,
                       UUID claimToken,
                       UUID terminalEventId,
                       Instant completedAt,
                       Instant createdAt,
                       Instant updatedAt,
                       Long version) {
        this.id = Objects.requireNonNull(id, "Job ID must not be null");
        this.deploymentId = deploymentId;
        this.stageExecutionId = stageExecutionId;
        this.projectId = Objects.requireNonNull(projectId, "Project ID must not be null");
        this.sourceSnapshotId = sourceSnapshotId;
        this.sourceType = sourceType != null ? sourceType : AnalysisSourceType.PIPELINE;
        this.repositoryUrl = repositoryUrl;
        this.branch = branch;
        this.commitHash = commitHash;
        this.storagePath = storagePath;
        this.requestedAppRoot = requestedAppRoot;
        this.status = status != null ? status : AnalysisStatus.PENDING;
        this.result = result;
        this.errorCode = errorCode;
        this.errorMessage = errorMessage;
        this.failureSignals = failureSignals != null ? List.copyOf(failureSignals) : List.of();
        this.failureWarnings = failureWarnings != null ? List.copyOf(failureWarnings) : List.of();
        this.failureCandidates = failureCandidates != null ? List.copyOf(failureCandidates) : List.of();
        this.ownerId = ownerId;
        this.leaseExpiresAt = leaseExpiresAt;
        this.claimToken = claimToken;
        this.terminalEventId = terminalEventId;
        this.completedAt = completedAt;
        this.createdAt = createdAt != null ? createdAt : Instant.now();
        this.updatedAt = updatedAt != null ? updatedAt : this.createdAt;
        this.version = version != null ? version : 0L;
    }

    public static AnalysisJob create(UUID deploymentId, UUID projectId) {
        return createWithId(UUID.randomUUID(), deploymentId, projectId);
    }

    public static AnalysisJob createWithId(UUID id, UUID deploymentId, UUID projectId) {
        Instant now = Instant.now();
        return new AnalysisJob(
                id != null ? id : UUID.randomUUID(),
                deploymentId,
                projectId,
                "ANALYZING",
                null,
                now,
                now,
                0L
        );
    }

    public void complete(AnalysisResult result) {
        complete(result, UUID.randomUUID(), Instant.now());
    }

    public void complete(AnalysisResult result, UUID terminalEventId, Instant completedAt) {
        this.status = AnalysisStatus.COMPLETED;
        this.result = Objects.requireNonNull(result, "AnalysisResult must not be null");
        this.errorCode = null;
        this.errorMessage = null;
        this.terminalEventId = terminalEventId != null ? terminalEventId : UUID.randomUUID();
        this.completedAt = completedAt != null ? completedAt : Instant.now();
        this.leaseExpiresAt = null;
        this.updatedAt = this.completedAt;
    }

    public void fail(String reason) {
        fail("ANALYSIS_FAILED", reason, List.of(), List.of(), List.of(), UUID.randomUUID(), Instant.now());
    }

    public void fail(String errorCode,
                     String reason,
                     List<AnalysisSignal> signals,
                     List<String> warnings,
                     List<CandidateApplication> candidates,
                     UUID terminalEventId,
                     Instant completedAt) {
        this.status = AnalysisStatus.FAILED;
        this.errorCode = (errorCode != null && !errorCode.isBlank()) ? errorCode : "ANALYSIS_FAILED";
        this.errorMessage = reason;
        this.failureSignals = signals != null ? List.copyOf(signals) : List.of();
        this.failureWarnings = warnings != null ? List.copyOf(warnings) : List.of();
        this.failureCandidates = candidates != null ? List.copyOf(candidates) : List.of();
        this.terminalEventId = terminalEventId != null ? terminalEventId : UUID.randomUUID();
        this.completedAt = completedAt != null ? completedAt : Instant.now();
        this.leaseExpiresAt = null;
        this.updatedAt = this.completedAt;
    }

    public boolean isTerminal() {
        return status.isTerminal();
    }

    public boolean isPipelineJob() {
        return sourceType == AnalysisSourceType.PIPELINE && deploymentId != null;
    }

    public UUID getId() { return id; }
    public UUID getDeploymentId() { return deploymentId; }
    public UUID getStageExecutionId() { return stageExecutionId; }
    public UUID getProjectId() { return projectId; }
    public UUID getSourceSnapshotId() { return sourceSnapshotId; }
    public AnalysisSourceType getSourceType() { return sourceType; }
    public String getRepositoryUrl() { return repositoryUrl; }
    public String getBranch() { return branch; }
    public String getCommitHash() { return commitHash; }
    public String getStoragePath() { return storagePath; }
    public String getRequestedAppRoot() { return requestedAppRoot; }
    public String getStatus() { return status.name(); }
    public AnalysisStatus getStatusEnum() { return status; }
    public AnalysisResult getResult() { return result; }
    public String getErrorCode() { return errorCode; }
    public String getErrorMessage() { return errorMessage; }
    public List<AnalysisSignal> getFailureSignals() { return failureSignals; }
    public List<String> getFailureWarnings() { return failureWarnings; }
    public List<CandidateApplication> getFailureCandidates() { return failureCandidates; }
    public String getOwnerId() { return ownerId; }
    public Instant getLeaseExpiresAt() { return leaseExpiresAt; }
    public UUID getClaimToken() { return claimToken; }
    public UUID getTerminalEventId() { return terminalEventId; }
    public Instant getCompletedAt() { return completedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Long getVersion() { return version; }
}
