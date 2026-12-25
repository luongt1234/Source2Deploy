package com.source2deploy.event.build;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.UUID;

public record BuildCancelRequestedEvent(
        UUID buildJobId,
        UUID deploymentId,
        UUID stageExecutionId,
        @JsonInclude(JsonInclude.Include.NON_NULL) BuildGroupRef group) {
    public BuildCancelRequestedEvent {
        if (group != null) {
            group.requireAttempt(buildJobId, deploymentId, stageExecutionId);
        }
    }

    public BuildCancelRequestedEvent(
            UUID buildJobId,
            UUID deploymentId,
            UUID stageExecutionId) {
        this(buildJobId, deploymentId, stageExecutionId, null);
    }
}
