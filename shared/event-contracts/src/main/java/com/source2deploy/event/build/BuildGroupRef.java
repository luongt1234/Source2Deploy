package com.source2deploy.event.build;

import com.source2deploy.event.manifest.ServiceDefinition;

import java.util.Objects;
import java.util.UUID;

/** Present only for jobs from an approved release. The existing job/child/stage IDs identify an attempt. */
public record BuildGroupRef(UUID releaseGroupId, String serviceKey, long manifestVersion, UUID sourceSnapshotId) {
    public BuildGroupRef {
        Objects.requireNonNull(releaseGroupId, "releaseGroupId");
        Objects.requireNonNull(sourceSnapshotId, "sourceSnapshotId");
        ServiceDefinition.validateKey(serviceKey);
        if (manifestVersion < 1) throw new IllegalArgumentException("Invalid manifest version");
    }

    public void requireAttempt(UUID buildJobId, UUID deploymentId, UUID stageExecutionId) {
        Objects.requireNonNull(buildJobId, "buildJobId");
        Objects.requireNonNull(deploymentId, "deploymentId");
        Objects.requireNonNull(stageExecutionId, "stageExecutionId");
    }
}
