package com.source2deploy.event.manifest;

import java.util.Objects;
import java.util.UUID;

/** The resolved source shared by all plans in this revision. */
public record ManifestSource(UUID projectId, UUID sourceSnapshotId, String commitHash,
                             String archiveChecksum, long sizeBytes) {
    public ManifestSource {
        Objects.requireNonNull(projectId, "projectId");
        Objects.requireNonNull(sourceSnapshotId, "sourceSnapshotId");
        if (commitHash == null || !commitHash.matches("(?i)[0-9a-f]{40}([0-9a-f]{24})?"))
            throw new IllegalArgumentException("Expected a resolved Git commit");
        if (archiveChecksum == null || !archiveChecksum.matches("(?i)[0-9a-f]{64}") || sizeBytes <= 0)
            throw new IllegalArgumentException("Invalid snapshot integrity metadata");
    }
}
