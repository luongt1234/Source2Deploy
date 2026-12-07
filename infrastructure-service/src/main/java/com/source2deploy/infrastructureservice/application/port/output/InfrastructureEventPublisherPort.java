package com.source2deploy.infrastructureservice.application.port.output;

import com.source2deploy.infrastructureservice.domain.model.InfrastructureDeployment;

import java.util.UUID;

public interface InfrastructureEventPublisherPort {
    void publishInfrastructureReady(InfrastructureDeployment deployment);
    void publishInfrastructureReady(InfrastructureDeployment deployment, UUID stageExecutionId);
    void publishInfrastructureFailed(InfrastructureDeployment deployment, String reason);
    void publishInfrastructureFailed(InfrastructureDeployment deployment, UUID stageExecutionId, String errorCode, String reason);
}
