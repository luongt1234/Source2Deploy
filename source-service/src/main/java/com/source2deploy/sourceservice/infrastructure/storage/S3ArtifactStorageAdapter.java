package com.source2deploy.sourceservice.infrastructure.storage;

import com.source2deploy.sourceservice.application.port.output.ArtifactStoragePort;
import com.source2deploy.sourceservice.domain.model.StorageType;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.NoSuchBucketException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Nén mã nguồn thành file .tar.gz (loại bỏ thư mục .git), tính SHA-256 và upload lên MinIO/AWS S3.
 */
@Component
public class S3ArtifactStorageAdapter implements ArtifactStoragePort {

    private static final Logger log = LoggerFactory.getLogger(S3ArtifactStorageAdapter.class);

    private final S3Client s3Client;
    private final String bucket;

    public S3ArtifactStorageAdapter(S3Client s3Client,
                                    @Value("${storage.s3.bucket:source2deploy-artifacts}") String bucket) {
        this.s3Client = s3Client;
        this.bucket = bucket;
    }

    @Override
    public StoredArtifact storeArchive(UUID projectId, UUID sourceId, Path sourceDir) {
        Path archivePath = null;
        try {
            ensureBucketExists();
            archivePath = Files.createTempFile("source-" + sourceId + "-", ".tar.gz");
            packTarGz(sourceDir, archivePath);

            long sizeBytes = Files.size(archivePath);
            String checksum = computeSha256(archivePath);
            String objectKey = "projects/" + projectId + "/sources/" + sourceId + ".tar.gz";

            PutObjectRequest putRequest = PutObjectRequest.builder()
                    .bucket(bucket)
                    .key(objectKey)
                    .contentType("application/gzip")
                    .build();
            s3Client.putObject(putRequest, RequestBody.fromFile(archivePath));

            String s3Uri = "s3://" + bucket + "/" + objectKey;
            log.info("Uploaded source archive {} ({} bytes, sha256={})", s3Uri, sizeBytes, checksum);
            return new StoredArtifact(StorageType.S3, s3Uri, checksum, sizeBytes);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to pack or upload source archive: " + e.getMessage(), e);
        } finally {
            if (archivePath != null) {
                try {
                    Files.deleteIfExists(archivePath);
                } catch (IOException ignored) {
                    // Best-effort cleanup of temp file
                }
            }
        }
    }

    @Override
    public void deleteArtifact(String storagePath) {
        if (storagePath == null || !storagePath.startsWith("s3://")) {
            return;
        }
        String withoutScheme = storagePath.substring("s3://".length());
        int slashIdx = withoutScheme.indexOf('/');
        if (slashIdx <= 0) {
            return;
        }
        String targetBucket = withoutScheme.substring(0, slashIdx);
        String key = withoutScheme.substring(slashIdx + 1);
        s3Client.deleteObject(DeleteObjectRequest.builder()
                .bucket(targetBucket)
                .key(key)
                .build());
    }

    private void ensureBucketExists() {
        try {
            s3Client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
        } catch (NoSuchBucketException ex) {
            s3Client.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
        }
    }

    private void packTarGz(Path sourceDir, Path archivePath) throws IOException {
        try (BufferedOutputStream bos = new BufferedOutputStream(Files.newOutputStream(archivePath));
             GzipCompressorOutputStream gzos = new GzipCompressorOutputStream(bos);
             TarArchiveOutputStream taos = new TarArchiveOutputStream(gzos)) {
            taos.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);

            Files.walkFileTree(sourceDir, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (".git".equals(dir.getFileName() != null ? dir.getFileName().toString() : "")) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    if (Files.isSymbolicLink(file)) {
                        return FileVisitResult.CONTINUE;
                    }
                    String entryName = sourceDir.relativize(file).toString().replace('\\', '/');
                    TarArchiveEntry entry = new TarArchiveEntry(file.toFile(), entryName);
                    taos.putArchiveEntry(entry);
                    Files.copy(file, taos);
                    taos.closeArchiveEntry();
                    return FileVisitResult.CONTINUE;
                }
            });
            taos.finish();
        }
    }

    private String computeSha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream is = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = is.read(buffer)) != -1) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }
}
