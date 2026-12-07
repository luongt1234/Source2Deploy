package com.source2deploy.event.source;

import java.time.Instant;
import java.util.UUID;

public record SourceFetchRequestedEvent(
        UUID commandId,
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        String repositoryUrl,
        String branch,
        String commitHash,
        Instant requestedAt
) {}
