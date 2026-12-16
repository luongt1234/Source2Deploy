package com.source2deploy.analyzerservice.infrastructure.storage;

import com.source2deploy.analyzerservice.application.port.output.SourceArtifactReaderPort;
import com.source2deploy.analyzerservice.domain.exception.ArtifactReadException;

/**
 * Routes s3:// URIs to S3SourceArtifactReader and local paths to LocalSourceArtifactReader.
 */
public class CompositeSourceArtifactReader implements SourceArtifactReaderPort {

    private final LocalSourceArtifactReader localReader;
    private final S3SourceArtifactReader s3Reader;

    public CompositeSourceArtifactReader(LocalSourceArtifactReader localReader,
                                         S3SourceArtifactReader s3Reader) {
        this.localReader = localReader;
        this.s3Reader = s3Reader;
    }

    @Override
    public ArtifactWorkspace open(SnapshotRef snapshotRef) {
        if (snapshotRef == null || snapshotRef.storagePath() == null || snapshotRef.storagePath().isBlank()) {
            throw new ArtifactReadException("SNAPSHOT_PATH_MISSING", "Snapshot storagePath is required", false);
        }
        if (snapshotRef.storagePath().trim().startsWith("s3://")) {
            if (s3Reader == null) {
                throw new ArtifactReadException("S3_READER_NOT_CONFIGURED",
                        "S3 artifact reader is not configured", false);
            }
            return s3Reader.open(snapshotRef);
        }
        return localReader.open(snapshotRef);
    }
}
