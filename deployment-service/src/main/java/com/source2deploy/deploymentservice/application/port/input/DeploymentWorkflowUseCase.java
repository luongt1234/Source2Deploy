package com.source2deploy.deploymentservice.application.port.input;

import com.source2deploy.event.analysis.BuildPlanDto;

import java.util.UUID;

public interface DeploymentWorkflowUseCase {

    void handleSourceFetched(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                             UUID snapshotId, String commitHash, String storagePath);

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

    void handleBuildFailed(UUID eventId, UUID deploymentId, UUID stageExecutionId,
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
