package com.source2deploy.event.build;

import java.time.Instant;
import java.util.UUID;

public record BuildCompletedEvent(
        UUID buildJobId,
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        String imageRepository,
        String imageTag,
        String imageDigest,
        long buildDurationMs,
        Instant completedAt
) {
    public BuildCompletedEvent(
            UUID buildJobId,
            UUID deploymentId,
            UUID projectId,
            String imageTag,
            String imageDigest,
            long buildDurationMs,
            Instant completedAt
    ) {
        this(buildJobId, deploymentId, null, projectId, null, imageTag, imageDigest, buildDurationMs, completedAt);
    }
}
