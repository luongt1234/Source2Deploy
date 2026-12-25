package com.source2deploy.analyzerservice.infrastructure.storage;

import com.source2deploy.analyzerservice.application.port.output.SourceArtifactReaderPort;
import com.source2deploy.analyzerservice.domain.exception.ArtifactReadException;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Downloads immutable .tar.gz snapshot archives from S3/MinIO into a dedicated per-claim
 * temporary directory and cleans up on both success and failure.
 */
public class S3SourceArtifactReader implements SourceArtifactReaderPort {

    private final S3Client s3Client;
    private final String allowedBucket;
    private final String allowedPrefix;
    private final TarGzSafeExtractor extractor;

    public S3SourceArtifactReader(S3Client s3Client,
                                  String allowedBucket,
                                  String allowedPrefix,
                                  TarGzSafeExtractor extractor) {
        this.s3Client = s3Client;
        this.allowedBucket = allowedBucket;
        this.allowedPrefix = allowedPrefix != null ? allowedPrefix : "";
        this.extractor = extractor != null ? extractor : new TarGzSafeExtractor();
    }

    @Override
    public ArtifactWorkspace open(SnapshotRef snapshotRef) {
        if (snapshotRef == null || snapshotRef.storagePath() == null || !snapshotRef.storagePath().startsWith("s3://")) {
            throw new ArtifactReadException("SNAPSHOT_URI_INVALID",
                    "S3 storagePath must start with s3://", false);
        }
        String withoutScheme = snapshotRef.storagePath().substring("s3://".length());
        int slash = withoutScheme.indexOf('/');
        if (slash <= 0 || slash == withoutScheme.length() - 1) {
            throw new ArtifactReadException("SNAPSHOT_URI_INVALID",
                    "Invalid S3 URI format: " + snapshotRef.storagePath(), false);
        }
        String bucket = withoutScheme.substring(0, slash);
        String key = withoutScheme.substring(slash + 1);

        if (allowedBucket != null && !allowedBucket.isBlank() && !allowedBucket.equals(bucket)) {
            throw new ArtifactReadException("SNAPSHOT_BUCKET_FORBIDDEN",
                    "Bucket not permitted for analyzer worker: " + bucket, false);
        }
        if (!allowedPrefix.isBlank() && !key.startsWith(allowedPrefix)) {
            throw new ArtifactReadException("SNAPSHOT_PREFIX_FORBIDDEN",
                    "Key prefix not permitted for analyzer worker", false);
        }

        Path tempDir = createTempWorkspace();
        try (ResponseInputStream<GetObjectResponse> s3Stream = s3Client.getObject(
                GetObjectRequest.builder().bucket(bucket).key(key).build())) {
            var entries = extractor.extractVerified(s3Stream, tempDir, snapshotRef.archiveChecksum(), snapshotRef.sizeBytes());
            return new LocalSourceArtifactReader.TempWorkspace(tempDir,entries);
        } catch (ArtifactReadException ex) {
            LocalSourceArtifactReader.deleteQuietly(tempDir);
            throw ex;
        } catch (NoSuchKeyException ex) {
            LocalSourceArtifactReader.deleteQuietly(tempDir);
            throw new ArtifactReadException("SNAPSHOT_NOT_FOUND",
                    "Snapshot object not found in storage: " + snapshotRef.storagePath(), false, ex);
        } catch (S3Exception ex) {
            LocalSourceArtifactReader.deleteQuietly(tempDir);
            boolean retryable = ex.statusCode() >= 500 || ex.statusCode() == 429;
            throw new ArtifactReadException("SNAPSHOT_STORAGE_ERROR",
                    "S3 error reading snapshot (" + ex.statusCode() + "): " + ex.getMessage(), retryable, ex);
        } catch (SdkException | IOException ex) {
            LocalSourceArtifactReader.deleteQuietly(tempDir);
            throw new ArtifactReadException("SNAPSHOT_STORAGE_TRANSIENT",
                    "Transient storage error reading snapshot: " + ex.getMessage(), true, ex);
        }
    }

    private Path createTempWorkspace() {
        try {
            return Files.createTempDirectory("s2d-analyzer-s3-");
        } catch (IOException ex) {
            throw new ArtifactReadException("WORKSPACE_CREATE_FAILED",
                    "Failed to create temp extraction workspace", true, ex);
        }
    }
}
