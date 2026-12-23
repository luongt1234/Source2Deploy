package com.source2deploy.event.build;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record BuildFailedEvent(
        UUID buildJobId,
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        String errorCode,
        String reason,
        String buildLogSnippet,
        Instant failedAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) BuildGroupRef group) {
    public BuildFailedEvent {
        if (group != null) {
            group.requireAttempt(buildJobId, deploymentId, stageExecutionId);
            Objects.requireNonNull(projectId, "projectId");
        }
    }

    public BuildFailedEvent(
            UUID buildJobId,
            UUID deploymentId,
            UUID stageExecutionId,
            UUID projectId,
            String errorCode,
            String reason,
            String buildLogSnippet,
            Instant failedAt) {
        this(buildJobId, deploymentId, stageExecutionId, projectId, errorCode, reason, buildLogSnippet, failedAt, null);
    }

    public BuildFailedEvent(
            UUID buildJobId,
            UUID deploymentId,
            UUID projectId,
            String reason,
            String buildLogSnippet,
            Instant failedAt
    ) {
        this(buildJobId, deploymentId, null, projectId, "BUILD_FAILED", reason, buildLogSnippet, failedAt);
    }
}
