package com.source2deploy.deploymentservice.application.port.input;

import com.source2deploy.event.analysis.BuildPlanDto;

import java.util.UUID;

public interface DeploymentWorkflowUseCase {

    default void handleSourceFetched(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                             UUID snapshotId, String commitHash, String storagePath) {
        handleSourceFetched(eventId, deploymentId, stageExecutionId, snapshotId, commitHash, storagePath, null, null);
    }

    void handleSourceFetched(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                             UUID snapshotId, String commitHash, String storagePath, String checksum, Long size);

    void handleSourceFetchFailed(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                                 String errorCode, String reason);

    default void handleAnalysisCompleted(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                                         UUID analysisJobId, String buildTool, String dockerfilePath, int port) {
        handleAnalysisCompleted(eventId, deploymentId, stageExecutionId, analysisJobId, buildTool, dockerfilePath, port, null);
    }

    void handleAnalysisCompleted(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                                 UUID analysisJobId, String buildTool, String dockerfilePath, int port,
                                 BuildPlanDto buildPlan);

    void handleAnalysisFailed(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                              String errorCode, String reason);

    void handleBuildCompleted(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                              UUID buildJobId, String imageRepository, String imageTag, String imageDigest);

    default void handleBuildFailed(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                                   String errorCode, String reason) {
        handleBuildFailed(eventId, deploymentId, stageExecutionId, null, errorCode, reason);
    }

    void handleBuildFailed(UUID eventId, UUID deploymentId, UUID stageExecutionId, UUID buildJobId,
                           String errorCode, String reason);

    void handleImagePushed(UUID eventId, UUID deploymentId, String imageDigest);

    void handleInfrastructureReady(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                                   String clusterArn, String targetGroupArn, String albDnsName);

    void handleInfrastructureFailed(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                                    String errorCode, String reason);

    void handleReleaseCompleted(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                                UUID releaseId, String liveUrl);

    void handleReleaseFailed(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                             UUID releaseId, String errorCode, String reason);

    int reconcileExpiredStages();
}
