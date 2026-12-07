package com.source2deploy.event.infrastructure;

import java.time.Instant;
import java.util.UUID;

public record InfrastructureRequestedEvent(
        UUID commandId,
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        String environment,
        int containerPort,
        Instant requestedAt
) {
    public InfrastructureRequestedEvent(
            UUID deploymentId,
            UUID projectId,
            String environment,
            int containerPort,
            Instant requestedAt
    ) {
        this(null, deploymentId, null, projectId, environment, containerPort, requestedAt);
    }
}
