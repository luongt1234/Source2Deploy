package com.source2deploy.deploymentservice.application.port.output;

import java.util.UUID;

public interface DeploymentInboxPort {
    boolean alreadyProcessed(String consumerName, UUID eventId);
    void recordProcessed(String consumerName, UUID eventId, UUID deploymentId, String eventType, String outcome);
}
