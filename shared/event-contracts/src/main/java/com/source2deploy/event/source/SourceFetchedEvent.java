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
        Instant fetchedAt,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        Instant expiresAt
) {
    public SourceFetchedEvent(UUID sourceSnapshotId, UUID deploymentId, UUID stageExecutionId, UUID projectId,
                              String repositoryUrl, String branch, String commitHash, String storageType,
                              String storagePath, String archiveChecksum, Long sizeBytes, Instant fetchedAt) {
        this(sourceSnapshotId, deploymentId, stageExecutionId, projectId, repositoryUrl, branch, commitHash,
                storageType, storagePath, archiveChecksum, sizeBytes, fetchedAt, null);
    }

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
