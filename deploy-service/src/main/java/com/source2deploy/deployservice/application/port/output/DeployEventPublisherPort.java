package com.source2deploy.deployservice.application.port.output;

import com.source2deploy.deployservice.domain.model.ApplicationRelease;

import java.util.UUID;

public interface DeployEventPublisherPort {
    void publishDeploymentCompleted(ApplicationRelease release);
    void publishReleaseCompleted(ApplicationRelease release, UUID stageExecutionId, String environment);
    void publishDeploymentFailed(ApplicationRelease release, String reason);
    void publishReleaseFailed(ApplicationRelease release, UUID stageExecutionId, String errorCode, String reason);
}
