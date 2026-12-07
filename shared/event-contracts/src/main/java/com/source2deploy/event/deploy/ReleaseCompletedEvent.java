package com.source2deploy.event.deploy;

import java.time.Instant;
import java.util.UUID;

public record ReleaseCompletedEvent(
        UUID releaseId,
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        String environment,
        String imageUrl,
        String liveUrl,
        Instant completedAt
) {}
