package com.source2deploy.event.registry;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.source2deploy.event.build.BuildGroupRef;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record ImagePushedEvent(
        UUID deploymentId,
        UUID projectId,
        String repositoryUri,
        String imageDigest,
        String fullImageUrl,
        Instant pushedAt,
        @JsonInclude(JsonInclude.Include.NON_NULL) UUID buildJobId,
        @JsonInclude(JsonInclude.Include.NON_NULL) UUID stageExecutionId,
        @JsonInclude(JsonInclude.Include.NON_NULL) BuildGroupRef group) {
    public ImagePushedEvent {
        if (group != null) {
            group.requireAttempt(buildJobId, deploymentId, stageExecutionId);
            Objects.requireNonNull(projectId, "projectId");
        }
    }

    public ImagePushedEvent(
            UUID deploymentId,
            UUID projectId,
            String repositoryUri,
            String imageDigest,
            String fullImageUrl,
            Instant pushedAt) {
        this(deploymentId, projectId, repositoryUri, imageDigest, fullImageUrl, pushedAt, null, null, null);
    }
}
