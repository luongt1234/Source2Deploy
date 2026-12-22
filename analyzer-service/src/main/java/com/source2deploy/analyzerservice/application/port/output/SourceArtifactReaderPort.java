package com.source2deploy.analyzerservice.application.port.output;

import java.nio.file.Path;
import java.util.UUID;

/** Output port for opening an immutable source snapshot into a readable local workspace. */
public interface SourceArtifactReaderPort {

    ArtifactWorkspace open(SnapshotRef snapshotRef);

    record SnapshotRef(
            UUID projectId,
            UUID sourceSnapshotId,
            String commitHash,
            String storagePath,
            String archiveChecksum,
            Long sizeBytes) {
        public SnapshotRef(
                UUID projectId, UUID sourceSnapshotId, String commitHash, String storagePath) {
            this(projectId, sourceSnapshotId, commitHash, storagePath, null, null);
        }
    }

    interface ArtifactWorkspace extends AutoCloseable {
        Path root();

        @Override
        void close();
    }
}
