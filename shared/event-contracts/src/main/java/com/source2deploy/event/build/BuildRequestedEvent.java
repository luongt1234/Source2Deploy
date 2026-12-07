package com.source2deploy.event.build;

import java.time.Instant;
import java.util.UUID;

public record BuildRequestedEvent(
        UUID buildJobId,
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        UUID sourceSnapshotId,
        String repositoryUrl,
        String branch,
        String commitHash,
        String storagePath,
        String dockerfilePath,
        String buildTool,
        Instant requestedAt
) {
    public BuildRequestedEvent(
            UUID buildJobId,
            UUID deploymentId,
            UUID projectId,
            String repositoryUrl,
            String branch,
            String commitHash,
            String dockerfilePath,
            String buildTool,
            Instant requestedAt
    ) {
        this(buildJobId, deploymentId, null, projectId, null,
                repositoryUrl, branch, commitHash, null, dockerfilePath, buildTool, requestedAt);
    }
}
