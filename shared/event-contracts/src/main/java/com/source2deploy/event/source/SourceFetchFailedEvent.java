package com.source2deploy.event.source;

import java.time.Instant;
import java.util.UUID;

public record SourceFetchFailedEvent(
        UUID sourceId,
        UUID deploymentId,
        UUID projectId,
        String repositoryUrl,
        String branch,
        String errorMessage,
        Instant failedAt
) {}
