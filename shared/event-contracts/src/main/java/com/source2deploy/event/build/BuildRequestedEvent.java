package com.source2deploy.event.build;

import java.time.Instant;
import java.util.UUID;

public record BuildRequestedEvent(
        UUID buildJobId,
        UUID deploymentId,
        UUID projectId,
        String repositoryUrl,
        String branch,
        String commitHash,
        String dockerfilePath,
        String buildTool,
        Instant requestedAt
) {}
