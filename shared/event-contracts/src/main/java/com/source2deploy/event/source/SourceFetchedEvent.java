package com.source2deploy.event.source;

import java.time.Instant;
import java.util.UUID;

public record SourceFetchedEvent(
        UUID sourceId,
        UUID deploymentId,
        UUID projectId,
        String repositoryUrl,
        String branch,
        String commitHash,
        String storageType,
        String storagePath,
        String archiveChecksum,
        Long sizeBytes,
        Instant fetchedAt
) {}
