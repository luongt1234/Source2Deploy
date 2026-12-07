package com.source2deploy.sourceservice.application.port.output;

import com.source2deploy.sourceservice.domain.model.SourceSnapshot;

import java.util.UUID;

public interface SourceEventPublisherPort {
    void publishSourceReady(SourceSnapshot snapshot);
    void publishSourceReady(SourceSnapshot snapshot, UUID deploymentId, UUID stageExecutionId);
    void publishSourceFailed(SourceSnapshot snapshot);
    void publishSourceFailed(SourceSnapshot snapshot, UUID deploymentId, UUID stageExecutionId, String errorCode);
}
