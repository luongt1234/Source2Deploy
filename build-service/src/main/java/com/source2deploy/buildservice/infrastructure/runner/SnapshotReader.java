package com.source2deploy.buildservice.infrastructure.runner;

import com.source2deploy.buildservice.application.port.output.BuildRunner.Failure;
import com.source2deploy.event.build.BuildRequestedEvent;

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.function.BooleanSupplier;

final class SnapshotReader {
    static final long MAX_BYTES = 200L * 1024 * 1024;
    private final S3Client client;
    private final String bucket;

    SnapshotReader(S3Client client, String bucket) {
        this.client = client;
        this.bucket = bucket;
    }

    void fetch(BuildRequestedEvent request, Path dir, BooleanSupplier active) throws IOException {
        String key =
                "projects/"
                        + request.projectId()
                        + "/sources/"
                        + request.sourceSnapshotId()
                        + ".tar.gz";
        if (!("s3://" + bucket + "/" + key).equals(request.storagePath())) {
            throw new Failure("SNAPSHOT_URI_INVALID", false);
        }
        if (request.sizeBytes() > MAX_BYTES) throw new Failure("SNAPSHOT_SIZE_INVALID", false);
        Path archive = dir.resolve("source.tgz");
        try (var input = client.getObject(b -> b.bucket(bucket).key(key))) {
            copyVerified(input, archive, request.sizeBytes(), request.archiveChecksum(), active);
        } catch (S3Exception ex) {
            throw new Failure(
                    ex.statusCode() == 404 ? "SNAPSHOT_NOT_FOUND" : "SNAPSHOT_STORAGE_ERROR",
                    ex.statusCode() >= 500 || ex.statusCode() == 429);
        } catch (software.amazon.awssdk.core.exception.SdkException ex) {
            throw new Failure("SNAPSHOT_STORAGE_ERROR", true);
        }
        extract(archive, Files.createDirectory(dir.resolve("repo")), active);
    }

    static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    static void copyVerified(
            InputStream in, Path dest, long size, String expected, BooleanSupplier active)
            throws IOException {
        MessageDigest digest = sha256();
        try (var out = Files.newOutputStream(dest, StandardOpenOption.CREATE_NEW)) {
            byte[] buffer = new byte[65536];
            long total = 0;
            for (int n; (n = in.read(buffer)) >= 0; ) {
                if (!active.getAsBoolean()) throw new Failure("BUILD_INTERRUPTED", false);
                if ((total += n) > size || total > MAX_BYTES)
                    throw new Failure("SNAPSHOT_SIZE_INVALID", false);
                digest.update(buffer, 0, n);
                out.write(buffer, 0, n);
            }
            if (total != size) throw new Failure("SNAPSHOT_SIZE_INVALID", false);
            if (!HexFormat.of().formatHex(digest.digest()).equalsIgnoreCase(expected)) {
                throw new Failure("SNAPSHOT_CHECKSUM_MISMATCH", false);
            }
        }
    }

    static void extract(Path archive, Path root, BooleanSupplier active) {
        try (var raw = Files.newInputStream(archive);
                var gzip = new GzipCompressorInputStream(raw);
                var tar = new TarArchiveInputStream(gzip)) {
            int entries = 0;
            long total = 0;
            for (var item = tar.getNextEntry(); item != null; item = tar.getNextEntry()) {
                if (!active.getAsBoolean()) throw new Failure("BUILD_INTERRUPTED", false);
                var name = item.getName();
                var path = root.resolve(name).normalize();
                if (!path.startsWith(root)
                        || name.contains("\\")
                        || name.contains(":")
                        || name.startsWith("/")
                        || item.isLink()
                        || item.isSymbolicLink()
                        || item.isSparse()
                        || (!item.isDirectory()
                                && item.getLinkFlag() != '0'
                                && item.getLinkFlag() != 0)) {
                    throw new Failure("ARCHIVE_UNSAFE_ENTRY", false);
                }
                if (++entries > 10000
                        || item.getSize() > 20L * 1024 * 1024
                        || (total += item.getSize()) > MAX_BYTES) {
                    throw new Failure("ARCHIVE_QUOTA_EXCEEDED", false);
                }
                if (ContextPolicy.excluded(root.relativize(path))) continue;
                if (item.isDirectory()) {
                    Files.createDirectories(path);
                } else {
                    Files.createDirectories(path.getParent());
                    ContextPolicy.copy(tar, path);
                    if ((item.getMode() & 0111) != 0) path.toFile().setExecutable(true, true);
                }
            }
        } catch (IOException | InvalidPathException ex) {
            throw new Failure("ARCHIVE_CORRUPT", false);
        }
    }
}
