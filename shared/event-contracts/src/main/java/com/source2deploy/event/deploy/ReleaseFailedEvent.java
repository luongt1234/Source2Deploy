package com.source2deploy.event.deploy;

import java.time.Instant;
import java.util.UUID;

public record ReleaseFailedEvent(
        UUID releaseId,
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        String errorCode,
        String reason,
        Instant failedAt
) {}
