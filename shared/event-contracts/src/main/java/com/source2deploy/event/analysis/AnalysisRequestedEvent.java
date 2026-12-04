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
        Instant requestedAt
) {}
