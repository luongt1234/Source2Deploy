package com.source2deploy.event.build;

import java.time.Instant;
import java.util.UUID;

public record BuildFailedEvent(
        UUID buildJobId,
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        String errorCode,
        String reason,
        String buildLogSnippet,
        Instant failedAt
) {
    public BuildFailedEvent(
            UUID buildJobId,
            UUID deploymentId,
            UUID projectId,
            String reason,
            String buildLogSnippet,
            Instant failedAt
    ) {
        this(buildJobId, deploymentId, null, projectId, "BUILD_FAILED", reason, buildLogSnippet, failedAt);
    }
}
