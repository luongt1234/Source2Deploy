package com.source2deploy.event.source;

import java.time.Instant;
import java.util.UUID;

public record SourceFetchedEvent(
        UUID sourceSnapshotId,
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        String repositoryUrl,
        String branch,
        String commitHash,
        String storageType,
        String storagePath,
        String archiveChecksum,
        Long sizeBytes,
        Instant fetchedAt
) {
    public SourceFetchedEvent(
            UUID sourceSnapshotId,
            UUID deploymentId,
            UUID stageExecutionId,
            UUID projectId,
            String repositoryUrl,
            String branch,
            String commitHash,
            String storagePath,
            Instant fetchedAt
    ) {
        this(sourceSnapshotId, deploymentId, stageExecutionId, projectId,
                repositoryUrl, branch, commitHash, null, storagePath, null, null, fetchedAt);
    }
}
