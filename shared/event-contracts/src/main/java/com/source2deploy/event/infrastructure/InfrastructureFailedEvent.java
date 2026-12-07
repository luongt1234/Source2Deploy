package com.source2deploy.event.infrastructure;

import java.time.Instant;
import java.util.UUID;

public record InfrastructureFailedEvent(
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        String errorCode,
        String reason,
        Instant failedAt
) {
    public InfrastructureFailedEvent(
            UUID deploymentId,
            UUID projectId,
            String reason,
            Instant failedAt
    ) {
        this(deploymentId, null, projectId, "INFRASTRUCTURE_FAILED", reason, failedAt);
    }
}
