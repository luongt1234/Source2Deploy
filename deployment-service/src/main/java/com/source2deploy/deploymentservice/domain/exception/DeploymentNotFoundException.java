package com.source2deploy.deploymentservice.domain.exception;

import com.source2deploy.common.exception.ResourceNotFoundException;

import java.util.UUID;

public class DeploymentNotFoundException extends ResourceNotFoundException {
    public DeploymentNotFoundException(UUID id) {
        super(DeploymentMessageCode.DEPLOYMENT_NOT_FOUND, id);
    }
}
