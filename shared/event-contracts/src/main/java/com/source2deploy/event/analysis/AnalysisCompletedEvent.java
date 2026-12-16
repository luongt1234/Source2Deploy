package com.source2deploy.event.analysis;

import java.time.Instant;
import java.util.UUID;

public record AnalysisCompletedEvent(
        UUID analysisJobId,
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        UUID sourceSnapshotId,
        String detectedLanguage,
        String detectedFramework,
        String runtimeVersion,
        String buildTool,
        int port,
        String dockerfilePath,
        BuildPlanDto buildPlan,
        Instant analyzedAt
) {
    public AnalysisCompletedEvent(
            UUID analysisJobId,
            UUID deploymentId,
            UUID stageExecutionId,
            UUID projectId,
            UUID sourceSnapshotId,
            String detectedLanguage,
            String detectedFramework,
            String runtimeVersion,
            String buildTool,
            int port,
            String dockerfilePath,
            Instant analyzedAt
    ) {
        this(analysisJobId, deploymentId, stageExecutionId, projectId, sourceSnapshotId,
                detectedLanguage, detectedFramework, runtimeVersion, buildTool, port, dockerfilePath, null, analyzedAt);
    }

    public AnalysisCompletedEvent(
            UUID analysisJobId,
            UUID deploymentId,
            UUID projectId,
            String detectedLanguage,
            String detectedFramework,
            String runtimeVersion,
            String buildTool,
            int port,
            String dockerfilePath,
            Instant analyzedAt
    ) {
        this(analysisJobId, deploymentId, null, projectId, null,
                detectedLanguage, detectedFramework, runtimeVersion, buildTool, port, dockerfilePath, null, analyzedAt);
    }
}
