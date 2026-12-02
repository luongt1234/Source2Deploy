package com.source2deploy.event.build;

import java.time.Instant;
import java.util.UUID;

public record BuildFailedEvent(
        UUID buildJobId,
        UUID deploymentId,
        UUID projectId,
        String reason,
        String buildLogSnippet,
        Instant failedAt
) {}
