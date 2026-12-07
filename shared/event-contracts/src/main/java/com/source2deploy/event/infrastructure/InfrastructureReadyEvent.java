package com.source2deploy.event.infrastructure;

import java.time.Instant;
import java.util.UUID;

public record InfrastructureReadyEvent(
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        String ecsClusterArn,
        String targetGroupArn,
        String albDnsName,
        Instant readyAt
) {
    public InfrastructureReadyEvent(
            UUID deploymentId,
            UUID projectId,
            String ecsClusterArn,
            String targetGroupArn,
            String albDnsName,
            Instant readyAt
    ) {
        this(deploymentId, null, projectId, ecsClusterArn, targetGroupArn, albDnsName, readyAt);
    }
}
