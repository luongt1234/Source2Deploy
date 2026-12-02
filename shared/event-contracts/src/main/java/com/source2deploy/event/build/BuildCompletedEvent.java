package com.source2deploy.event.build;

import java.time.Instant;
import java.util.UUID;

public record BuildCompletedEvent(
        UUID buildJobId,
        UUID deploymentId,
        UUID projectId,
        String imageTag,
        String imageDigest,
        long buildDurationMs,
        Instant completedAt
) {}
