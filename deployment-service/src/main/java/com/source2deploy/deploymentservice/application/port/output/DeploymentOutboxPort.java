package com.source2deploy.deploymentservice.application.port.output;

import java.util.UUID;

public interface DeploymentOutboxPort {
    void enqueue(UUID commandId,
                 UUID deploymentId,
                 UUID stageExecutionId,
                 String topic,
                 String partitionKey,
                 String eventType,
                 Object payload);

    int cancelPendingForDeployment(UUID deploymentId);

    boolean hasDispatchedCommand(UUID deploymentId);
}
