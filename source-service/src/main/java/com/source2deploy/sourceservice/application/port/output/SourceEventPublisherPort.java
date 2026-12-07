package com.source2deploy.sourceservice.application.port.output;

import com.source2deploy.sourceservice.domain.model.SourceSnapshot;

import java.util.UUID;

public interface SourceEventPublisherPort {
    void publishSourceReady(SourceSnapshot snapshot);
    void publishSourceReady(SourceSnapshot snapshot, UUID deploymentId, UUID stageExecutionId);
    void publishSourceFailed(UUID snapshotId, UUID deploymentId, UUID stageExecutionId,
                             UUID projectId, String errorCode, String reason);
}
