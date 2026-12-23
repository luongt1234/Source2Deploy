package com.source2deploy.event.manifest;

import java.util.Objects;
import java.util.UUID;

/** Identifies one analysis attempt on the coordinator deployment, before child jobs exist. */
public record ManifestAnalysisRef(UUID commandId, UUID releaseGroupId, UUID deploymentId, UUID stageExecutionId) {
    public ManifestAnalysisRef {
        Objects.requireNonNull(commandId, "commandId");
        Objects.requireNonNull(releaseGroupId, "releaseGroupId");
        Objects.requireNonNull(deploymentId, "deploymentId");
        Objects.requireNonNull(stageExecutionId, "stageExecutionId");
    }
}
