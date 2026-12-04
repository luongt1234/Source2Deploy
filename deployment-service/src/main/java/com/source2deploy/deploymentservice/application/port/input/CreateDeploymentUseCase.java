package com.source2deploy.deploymentservice.application.port.input;

import com.source2deploy.deploymentservice.application.command.CreateDeploymentCommand;
import com.source2deploy.deploymentservice.application.dto.DeploymentDto;

public interface CreateDeploymentUseCase {
    DeploymentDto createDeployment(CreateDeploymentCommand command);
    CreateDeploymentResult createOrReplayDeployment(CreateDeploymentCommand command);

    record CreateDeploymentResult(DeploymentDto deployment, boolean created) {}
}
