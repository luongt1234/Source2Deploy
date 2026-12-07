package com.source2deploy.event.analysis;

import java.time.Instant;
import java.util.UUID;

public record AnalysisFailedEvent(
        UUID analysisJobId,
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        String errorCode,
        String reason,
        Instant failedAt
) {
    public AnalysisFailedEvent(
            UUID analysisJobId,
            UUID deploymentId,
            UUID projectId,
            String reason,
            Instant failedAt
    ) {
        this(analysisJobId, deploymentId, null, projectId, "ANALYSIS_FAILED", reason, failedAt);
    }
}
