package com.source2deploy.buildservice.application.port.output;

import com.source2deploy.buildservice.domain.model.BuildJob;

import java.util.UUID;

public interface BuildEventPublisherPort {
    void publishBuildCompleted(BuildJob job);
    void publishBuildCompleted(BuildJob job, UUID stageExecutionId, String imageRepository);
    void publishBuildFailed(BuildJob job, String reason);
    void publishBuildFailed(BuildJob job, UUID stageExecutionId, String errorCode, String reason);
}
