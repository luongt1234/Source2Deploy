package com.source2deploy.event.analysis;

import java.time.Instant;
import java.util.UUID;

public record AnalysisRequestedEvent(
        UUID commandId,
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        UUID sourceSnapshotId,
        String repositoryUrl,
        String branch,
        String commitHash,
        String storagePath,
        String appRoot,
        Instant requestedAt,
        String archiveChecksum,
        Long sizeBytes) {
    public AnalysisRequestedEvent(
            UUID commandId,
            UUID deploymentId,
            UUID stageExecutionId,
            UUID projectId,
            UUID sourceSnapshotId,
            String repositoryUrl,
            String branch,
            String commitHash,
            String storagePath,
            String appRoot,
            Instant requestedAt) {
        this(
                commandId,
                deploymentId,
                stageExecutionId,
                projectId,
                sourceSnapshotId,
                repositoryUrl,
                branch,
                commitHash,
                storagePath,
                appRoot,
                requestedAt,
                null,
                null);
    }

    public AnalysisRequestedEvent(
            UUID commandId,
            UUID deploymentId,
            UUID stageExecutionId,
            UUID projectId,
            UUID sourceSnapshotId,
            String repositoryUrl,
            String branch,
            String commitHash,
            String storagePath,
            Instant requestedAt) {
        this(
                commandId,
                deploymentId,
                stageExecutionId,
                projectId,
                sourceSnapshotId,
                repositoryUrl,
                branch,
                commitHash,
                storagePath,
                null,
                requestedAt);
    }
}
