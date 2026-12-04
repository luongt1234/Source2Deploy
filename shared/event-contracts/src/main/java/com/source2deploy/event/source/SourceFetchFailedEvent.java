package com.source2deploy.event.source;

import java.time.Instant;
import java.util.UUID;

public record SourceFetchFailedEvent(
        UUID sourceSnapshotId,
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        String errorCode,
        String reason,
        Instant failedAt
) {}
