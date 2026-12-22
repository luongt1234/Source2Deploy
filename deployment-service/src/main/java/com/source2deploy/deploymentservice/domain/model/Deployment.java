package com.source2deploy.deploymentservice.domain.model;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Pure Java Domain Entity - Deployment Aggregate Root.
 * Enforces sequential stage progression, single active stage invariant,
 * and execution-ID matching across retries/late deliveries.
 */
public class Deployment {

    public static final int WORKFLOW_VERSION_V1 = 1;
    public static final int WORKFLOW_VERSION_V2 = 2;

    private final UUID id;
    private final UUID projectId;
    private final String repositoryUrl;
    private final String branch;
    private String commitHash;
    private final String environment;
    private final int workflowVersion;
    private DeploymentStatus status;
    private String liveUrl;

    private UUID sourceSnapshotId;
    private String sourceStoragePath;

    private UUID analysisJobId;
    private String buildTool;
    private String dockerfilePath;
    private Integer containerPort;
    private String buildPlanJson;
    private String archiveChecksum;
    private Long archiveSize;

    public void snapshotIntegrity(String checksum, Long size) {
        archiveChecksum = checksum;
        archiveSize = size;
    }

    public String getArchiveChecksum() { return archiveChecksum; }
    public Long getArchiveSize() { return archiveSize; }

    public void assignBuildJob(UUID jobId) {
        requireStatus(DeploymentStatus.BUILDING);
        this.buildJobId = java.util.Objects.requireNonNull(jobId);
    }

    private UUID buildJobId;
    private String imageRepository;
    private String imageTag;
    private String imageDigest;

    private String ecsClusterArn;
    private String targetGroupArn;
    private String albDnsName;

    private UUID releaseId;
    private String errorCode;
    private String errorMessage;
    private Instant completedAt;
    private String createdBy;

    private final List<DeploymentStage> stages;
    private final Instant createdAt;
    private Instant updatedAt;
    private Long version;

    public Deployment(UUID id, UUID projectId, String repositoryUrl, String branch,
                      String commitHash, DeploymentStatus status, String liveUrl,
                      List<DeploymentStage> stages, Instant createdAt, Instant updatedAt,
                      Long version) {
        this(id, projectId, repositoryUrl, branch, commitHash, "production", WORKFLOW_VERSION_V1,
                status, liveUrl, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                null, null, null, null, stages, createdAt, updatedAt, version);
    }

    public Deployment(UUID id,
                      UUID projectId,
                      String repositoryUrl,
                      String branch,
                      String commitHash,
                      String environment,
                      int workflowVersion,
                      DeploymentStatus status,
                      String liveUrl,
                      UUID sourceSnapshotId,
                      String sourceStoragePath,
                      UUID analysisJobId,
                      String buildTool,
                      String dockerfilePath,
                      Integer containerPort,
                      UUID buildJobId,
                      String imageRepository,
                      String imageTag,
                      String imageDigest,
                      String ecsClusterArn,
                      String targetGroupArn,
                      String albDnsName,
                      UUID releaseId,
                      String errorCode,
                      String errorMessage,
                      Instant completedAt,
                      String createdBy,
                      List<DeploymentStage> stages,
                      Instant createdAt,
                      Instant updatedAt,
                      Long version) {
        this.id = Objects.requireNonNull(id, "Deployment ID must not be null");
        this.projectId = Objects.requireNonNull(projectId, "Project ID must not be null");
        this.repositoryUrl = Objects.requireNonNull(repositoryUrl, "Repository URL must not be null");
        this.branch = (branch == null || branch.isBlank()) ? "main" : branch.trim();
        this.commitHash = (commitHash == null || commitHash.isBlank()) ? null : commitHash.trim();
        this.environment = (environment == null || environment.isBlank()) ? "production" : environment.trim();
        this.workflowVersion = workflowVersion > 0 ? workflowVersion : WORKFLOW_VERSION_V2;
        this.status = status != null ? status : DeploymentStatus.PENDING;
        this.liveUrl = liveUrl;
        this.sourceSnapshotId = sourceSnapshotId;
        this.sourceStoragePath = sourceStoragePath;
        this.analysisJobId = analysisJobId;
        this.buildTool = buildTool;
        this.dockerfilePath = dockerfilePath;
        this.containerPort = containerPort;
        this.buildJobId = buildJobId;
        this.imageRepository = imageRepository;
        this.imageTag = imageTag;
        this.imageDigest = imageDigest;
        this.ecsClusterArn = ecsClusterArn;
        this.targetGroupArn = targetGroupArn;
        this.albDnsName = albDnsName;
        this.releaseId = releaseId;
        this.errorCode = errorCode;
        this.errorMessage = errorMessage;
        this.completedAt = completedAt;
        this.createdBy = createdBy;
        this.stages = stages != null ? new ArrayList<>(stages) : new ArrayList<>();
        this.createdAt = createdAt != null ? createdAt : Instant.now();
        this.updatedAt = updatedAt != null ? updatedAt : this.createdAt;
        this.version = version != null ? version : 0L;
    }

    public static Deployment create(UUID projectId, String repositoryUrl, String branch, String commitHash) {
        return create(projectId, repositoryUrl, branch, commitHash, "production", WORKFLOW_VERSION_V2, null, Instant.now());
    }

    public static Deployment create(UUID projectId,
                                    String repositoryUrl,
                                    String branch,
                                    String commitHash,
                                    String environment,
                                    int workflowVersion,
                                    String createdBy,
                                    Instant now) {
        Instant ts = now != null ? now : Instant.now();
        return new Deployment(
                UUID.randomUUID(),
                projectId,
                repositoryUrl,
                branch,
                commitHash,
                environment,
                workflowVersion,
                DeploymentStatus.PENDING,
                null,
                null, null,
                null, null, null, null,
                null, null, null, null,
                null, null, null,
                null, null, null, null,
                createdBy,
                new ArrayList<>(),
                ts,
                ts,
                0L
        );
    }

    public Optional<DeploymentStage> activeStage() {
        for (int i = stages.size() - 1; i >= 0; i--) {
            DeploymentStage s = stages.get(i);
            if (s.isOpen()) {
                return Optional.of(s);
            }
        }
        return Optional.empty();
    }

    public boolean matchesActiveExecution(UUID executionId) {
        if (executionId == null) {
            return activeStage().isPresent();
        }
        return activeStage()
                .map(s -> executionId.equals(s.stageExecutionId()))
                .orElse(false);
    }

    public DeploymentStage startSourceFetch(Instant now, Instant deadlineAt) {
        requireStatus(DeploymentStatus.PENDING);
        ensureNoOpenStage();
        Instant ts = ts(now);
        this.status = DeploymentStatus.FETCHING_SOURCE;
        DeploymentStage stage = DeploymentStage.open(
                DeploymentStage.STAGE_SOURCE_FETCH, nextSequenceOrder(), 1, ts, deadlineAt);
        this.stages.add(stage);
        this.updatedAt = ts;
        return stage;
    }

    public DeploymentStage startAnalysis(Instant now, Instant deadlineAt) {
        requireStatus(DeploymentStatus.PENDING);
        ensureNoOpenStage();
        Instant ts = ts(now);
        this.status = DeploymentStatus.ANALYZING;
        DeploymentStage stage = DeploymentStage.open(
                DeploymentStage.STAGE_SOURCE_ANALYSIS, nextSequenceOrder(), 1, ts, deadlineAt);
        this.stages.add(stage);
        this.updatedAt = ts;
        return stage;
    }

    public void startAnalysis() {
        startAnalysis(Instant.now(), null);
    }

    public DeploymentStage completeSourceFetch(UUID executionId,
                                               UUID snapshotId,
                                               String resolvedCommit,
                                               String storagePath,
                                               Instant now,
                                               Instant analysisDeadline) {
        requireStatus(DeploymentStatus.FETCHING_SOURCE);
        verifyExecutionId(executionId);
        Instant ts = ts(now);

        closeActiveStage(s -> s.complete("Snapshot ready: " + snapshotId, ts));
        this.sourceSnapshotId = Objects.requireNonNull(snapshotId, "Snapshot ID must not be null");
        if (resolvedCommit != null && !resolvedCommit.isBlank()) {
            this.commitHash = resolvedCommit.trim();
        }
        this.sourceStoragePath = storagePath;
        this.status = DeploymentStatus.ANALYZING;

        DeploymentStage next = DeploymentStage.open(
                DeploymentStage.STAGE_SOURCE_ANALYSIS, nextSequenceOrder(), 1, ts, analysisDeadline);
        this.stages.add(next);
        this.updatedAt = ts;
        return next;
    }

    public DeploymentStage completeAnalysis(UUID executionId,
                                            UUID analysisJobId,
                                            String buildTool,
                                            String dockerfilePath,
                                            Integer containerPort,
                                            Instant now,
                                            Instant buildDeadline) {
        return completeAnalysis(executionId, analysisJobId, buildTool, dockerfilePath, containerPort, null, now, buildDeadline);
    }

    public DeploymentStage completeAnalysis(UUID executionId,
                                            UUID analysisJobId,
                                            String buildTool,
                                            String dockerfilePath,
                                            Integer containerPort,
                                            String buildPlanJson,
                                            Instant now,
                                            Instant buildDeadline) {
        requireStatus(DeploymentStatus.ANALYZING);
        verifyExecutionId(executionId);
        Instant ts = ts(now);

        boolean hasBuildPlan = buildPlanJson != null && !buildPlanJson.isBlank();
        String stageDetail = hasBuildPlan
                ? "Detected " + buildTool + " (plan attached)"
                : "Detected " + buildTool + " (" + dockerfilePath + ")";
        closeActiveStage(s -> s.complete(stageDetail, ts));
        this.analysisJobId = analysisJobId;
        this.buildTool = (buildTool != null && !buildTool.isBlank()) ? buildTool : "maven";
        if (hasBuildPlan) {
            this.buildPlanJson = buildPlanJson;
            this.dockerfilePath = (dockerfilePath != null && !dockerfilePath.isBlank()) ? dockerfilePath : null;
        } else {
            this.dockerfilePath = (dockerfilePath != null && !dockerfilePath.isBlank()) ? dockerfilePath : "Dockerfile";
        }
        this.containerPort = (containerPort != null && containerPort > 0) ? containerPort : 8080;
        this.status = DeploymentStatus.BUILDING;

        DeploymentStage next = DeploymentStage.open(
                DeploymentStage.STAGE_CONTAINER_BUILD, nextSequenceOrder(), 1, ts, buildDeadline);
        this.stages.add(next);
        this.updatedAt = ts;
        return next;
    }

    public DeploymentStage completeBuild(UUID executionId,
                                         UUID buildJobId,
                                         String imageRepository,
                                         String imageTag,
                                         String imageDigest,
                                         Instant now,
                                         Instant infraDeadline) {
        if (this.status != DeploymentStatus.BUILDING && this.status != DeploymentStatus.PUSHING_IMAGE) {
            throw new IllegalStateException("Cannot complete build from status: " + this.status);
        }
        verifyExecutionId(executionId);
        Instant ts = ts(now);

        closeActiveStage(s -> s.complete("Built image " + imageTag + " (" + imageDigest + ")", ts));
        this.buildJobId = buildJobId;
        this.imageRepository = imageRepository;
        this.imageTag = imageTag;
        this.imageDigest = imageDigest;
        this.status = DeploymentStatus.PROVISIONING_INFRA;

        DeploymentStage next = DeploymentStage.open(
                DeploymentStage.STAGE_INFRASTRUCTURE_PROVISIONING, nextSequenceOrder(), 1, ts, infraDeadline);
        this.stages.add(next);
        this.updatedAt = ts;
        return next;
    }

    public DeploymentStage completeInfrastructure(UUID executionId,
                                                  String clusterArn,
                                                  String targetGroupArn,
                                                  String albDnsName,
                                                  Instant now,
                                                  Instant deployDeadline) {
        requireStatus(DeploymentStatus.PROVISIONING_INFRA);
        verifyExecutionId(executionId);
        Instant ts = ts(now);

        closeActiveStage(s -> s.complete("Provisioned ALB " + albDnsName, ts));
        this.ecsClusterArn = clusterArn;
        this.targetGroupArn = targetGroupArn;
        this.albDnsName = albDnsName;
        this.status = DeploymentStatus.DEPLOYING;

        DeploymentStage next = DeploymentStage.open(
                DeploymentStage.STAGE_APPLICATION_DEPLOYMENT, nextSequenceOrder(), 1, ts, deployDeadline);
        this.stages.add(next);
        this.updatedAt = ts;
        return next;
    }

    public void completeRelease(UUID executionId, UUID releaseId, String liveUrl, Instant now) {
        requireStatus(DeploymentStatus.DEPLOYING);
        verifyExecutionId(executionId);
        Instant ts = ts(now);

        closeActiveStage(s -> s.complete("Release active: " + liveUrl, ts));
        this.releaseId = releaseId;
        this.liveUrl = liveUrl;
        this.status = DeploymentStatus.COMPLETED;
        this.completedAt = ts;
        this.updatedAt = ts;
    }

    public void failStage(UUID executionId, String stageName, String errorCode, String safeReason, Instant now) {
        if (this.status.isTerminal()) {
            throw new IllegalStateException("Deployment is already terminal: " + this.status);
        }
        if (executionId != null && activeStage().isPresent()) {
            verifyExecutionId(executionId);
        }
        Instant ts = ts(now);
        if (activeStage().isPresent()) {
            closeActiveStage(s -> s.fail(errorCode, safeReason, ts));
        } else {
            this.stages.add(new DeploymentStage(
                    UUID.randomUUID(),
                    executionId != null ? executionId : UUID.randomUUID(),
                    stageName != null ? stageName : this.status.name(),
                    nextSequenceOrder(),
                    1,
                    DeploymentStage.STATUS_FAILED,
                    ts,
                    ts,
                    null,
                    errorCode,
                    safeReason
            ));
        }
        this.status = DeploymentStatus.FAILED;
        this.errorCode = errorCode;
        this.errorMessage = safeReason;
        this.completedAt = ts;
        this.updatedAt = ts;
    }

    public void timeoutActiveStage(String message, Instant now) {
        if (this.status.isTerminal()) {
            return;
        }
        Instant ts = ts(now);
        closeActiveStage(s -> s.timeout(message, ts));
        this.status = DeploymentStatus.FAILED;
        this.errorCode = "STAGE_TIMEOUT";
        this.errorMessage = message;
        this.completedAt = ts;
        this.updatedAt = ts;
    }

    public void cancelImmediately(String reason, Instant now) {
        if (this.status == DeploymentStatus.CANCELLED) {
            return;
        }
        if (this.status == DeploymentStatus.COMPLETED || this.status == DeploymentStatus.FAILED) {
            throw new IllegalStateException("Cannot cancel a completed or failed deployment");
        }
        if (this.status == DeploymentStatus.DEPLOYING) {
            throw new IllegalStateException("Cannot cancel deployment once application rollout has started");
        }
        Instant ts = ts(now);
        closeActiveStage(s -> s.cancel(reason, ts));
        this.status = DeploymentStatus.CANCELLED;
        this.errorCode = "CANCELLED";
        this.errorMessage = reason;
        this.completedAt = ts;
        this.updatedAt = ts;
    }

    public void requestCancel(Instant now) {
        if (this.status == DeploymentStatus.CANCELLED || this.status == DeploymentStatus.CANCEL_REQUESTED) {
            return;
        }
        if (this.status == DeploymentStatus.COMPLETED || this.status == DeploymentStatus.FAILED) {
            throw new IllegalStateException("Cannot cancel a completed or failed deployment");
        }
        if (this.status == DeploymentStatus.DEPLOYING) {
            throw new IllegalStateException("Cannot cancel deployment once application rollout has started");
        }
        this.status = DeploymentStatus.CANCEL_REQUESTED;
        this.updatedAt = ts(now);
    }

    public void confirmCancelled(String reason, Instant now) {
        if (this.status == DeploymentStatus.CANCELLED) {
            return;
        }
        if (this.status.isTerminal()) {
            throw new IllegalStateException("Deployment is already terminal: " + this.status);
        }
        Instant ts = ts(now);
        closeActiveStage(s -> s.cancel(reason, ts));
        this.status = DeploymentStatus.CANCELLED;
        this.errorCode = "CANCELLED";
        this.errorMessage = reason;
        this.completedAt = ts;
        this.updatedAt = ts;
    }

    public void cancel() {
        cancelImmediately("Cancelled by user", Instant.now());
    }

    private void requireStatus(DeploymentStatus expected) {
        if (this.status != expected) {
            throw new IllegalStateException("Expected status " + expected + " but was " + this.status);
        }
    }

    private void ensureNoOpenStage() {
        if (activeStage().isPresent()) {
            throw new IllegalStateException("An active stage is already open: " + activeStage().get().stageName());
        }
    }

    private void verifyExecutionId(UUID executionId) {
        if (executionId == null) {
            return;
        }
        DeploymentStage active = activeStage()
                .orElseThrow(() -> new IllegalStateException("No active stage for execution " + executionId));
        if (!executionId.equals(active.stageExecutionId())) {
            throw new IllegalStateException(
                    "Stale or mismatched stageExecutionId " + executionId + " (active: " + active.stageExecutionId() + ")");
        }
    }

    private void closeActiveStage(java.util.function.UnaryOperator<DeploymentStage> updater) {
        for (int i = stages.size() - 1; i >= 0; i--) {
            if (stages.get(i).isOpen()) {
                stages.set(i, updater.apply(stages.get(i)));
                return;
            }
        }
    }

    private int nextSequenceOrder() {
        return stages.size() + 1;
    }

    private Instant ts(Instant now) {
        return now != null ? now : Instant.now();
    }

    public UUID getId() { return id; }
    public UUID getProjectId() { return projectId; }
    public String getRepositoryUrl() { return repositoryUrl; }
    public String getBranch() { return branch; }
    public String getCommitHash() { return commitHash; }
    public String getEnvironment() { return environment; }
    public int getWorkflowVersion() { return workflowVersion; }
    public DeploymentStatus getStatus() { return status; }
    public String getLiveUrl() { return liveUrl; }
    public UUID getSourceSnapshotId() { return sourceSnapshotId; }
    public String getSourceStoragePath() { return sourceStoragePath; }
    public UUID getAnalysisJobId() { return analysisJobId; }
    public String getBuildTool() { return buildTool; }
    public String getDockerfilePath() { return dockerfilePath; }
    public Integer getContainerPort() { return containerPort; }
    public String getBuildPlanJson() { return buildPlanJson; }
    public void restoreBuildPlanJson(String buildPlanJson) { this.buildPlanJson = buildPlanJson; }
    public UUID getBuildJobId() { return buildJobId; }
    public String getImageRepository() { return imageRepository; }
    public String getImageTag() { return imageTag; }
    public String getImageDigest() { return imageDigest; }
    public String getEcsClusterArn() { return ecsClusterArn; }
    public String getTargetGroupArn() { return targetGroupArn; }
    public String getAlbDnsName() { return albDnsName; }
    public UUID getReleaseId() { return releaseId; }
    public String getErrorCode() { return errorCode; }
    public String getErrorMessage() { return errorMessage; }
    public Instant getCompletedAt() { return completedAt; }
    public String getCreatedBy() { return createdBy; }
    public List<DeploymentStage> getStages() { return Collections.unmodifiableList(stages); }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Long getVersion() { return version; }
}
