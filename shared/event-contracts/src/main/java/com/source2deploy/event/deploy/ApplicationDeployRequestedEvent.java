package com.source2deploy.event.deploy;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public record ApplicationDeployRequestedEvent(
        UUID commandId,
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        String environment,
        String imageUrl,
        String imageDigest,
        String ecsClusterArn,
        String targetGroupArn,
        String albDnsName,
        int containerPort,
        Map<String, String> environmentVariables,
        Instant requestedAt
) {
    public ApplicationDeployRequestedEvent(
            UUID deploymentId,
            UUID projectId,
            String imageUrl,
            String ecsClusterArn,
            String targetGroupArn,
            int containerPort,
            Instant requestedAt
    ) {
        this(null, deploymentId, null, projectId, "production", imageUrl, null,
                ecsClusterArn, targetGroupArn, null, containerPort, Map.of(), requestedAt);
    }
}
