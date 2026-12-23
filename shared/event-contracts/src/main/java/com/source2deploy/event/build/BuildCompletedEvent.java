package com.source2deploy.event.build;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record BuildCompletedEvent(
        UUID buildJobId,
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        String imageRepository,
        String imageTag,
        String imageDigest,
        long buildDurationMs,
        Instant completedAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) BuildGroupRef group) {
    public BuildCompletedEvent {
        if (group != null) {
            group.requireAttempt(buildJobId, deploymentId, stageExecutionId);
            Objects.requireNonNull(projectId, "projectId");
        }
    }

    public BuildCompletedEvent(
            UUID buildJobId,
            UUID deploymentId,
            UUID stageExecutionId,
            UUID projectId,
            String imageRepository,
            String imageTag,
            String imageDigest,
            long buildDurationMs,
            Instant completedAt) {
        this(buildJobId, deploymentId, stageExecutionId, projectId, imageRepository, imageTag, imageDigest, buildDurationMs, completedAt, null);
    }

    public BuildCompletedEvent(
            UUID buildJobId,
            UUID deploymentId,
            UUID projectId,
            String imageTag,
            String imageDigest,
            long buildDurationMs,
            Instant completedAt
    ) {
        this(buildJobId, deploymentId, null, projectId, null, imageTag, imageDigest, buildDurationMs, completedAt);
    }
}
