package com.source2deploy.analyzerservice.infrastructure.storage;

import com.source2deploy.analyzerservice.application.port.output.SourceArtifactReaderPort;
import com.source2deploy.analyzerservice.domain.exception.ArtifactReadException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * Reads snapshots from a configured local root directory (read-only borrowed workspace)
 * or extracts local .tar.gz archives into a temporary directory that is cleaned on close.
 */
public class LocalSourceArtifactReader implements SourceArtifactReaderPort {

    private final Path allowedRoot;
    private final TarGzSafeExtractor extractor;

    public LocalSourceArtifactReader(Path allowedRoot, TarGzSafeExtractor extractor) {
        this.allowedRoot = allowedRoot != null ? allowedRoot.toAbsolutePath().normalize() : null;
        this.extractor = extractor != null ? extractor : new TarGzSafeExtractor();
    }

    @Override
    public ArtifactWorkspace open(SnapshotRef snapshotRef) {
        if (snapshotRef == null || snapshotRef.storagePath() == null || snapshotRef.storagePath().isBlank()) {
            throw new ArtifactReadException("SNAPSHOT_PATH_MISSING", "Snapshot storagePath is required", false);
        }

        Path candidate = resolveCandidate(snapshotRef.storagePath());
        if (!Files.exists(candidate)) {
            throw new ArtifactReadException("SNAPSHOT_NOT_FOUND",
                    "Local snapshot path does not exist: " + snapshotRef.storagePath(), false);
        }

        Path realCandidate;
        try {
            realCandidate = candidate.toRealPath();
            if (allowedRoot != null && Files.exists(allowedRoot)) {
                Path realRoot = allowedRoot.toRealPath();
                if (!realCandidate.startsWith(realRoot)) {
                    throw new ArtifactReadException("SNAPSHOT_PATH_FORBIDDEN",
                            "Local snapshot path escapes configured root", false);
                }
            }
        } catch (ArtifactReadException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new ArtifactReadException("SNAPSHOT_READ_ERROR",
                    "Failed to resolve local snapshot path: " + ex.getMessage(), false, ex);
        }

        if (Files.isDirectory(realCandidate)) {
            if (snapshotRef.archiveChecksum() != null || snapshotRef.sizeBytes() != null)
                throw new ArtifactReadException("SNAPSHOT_ARCHIVE_REQUIRED",
                        "A directory cannot be verified against an archive checksum", false);
            return new BorrowedWorkspace(realCandidate);
        }

        if (realCandidate.getFileName().toString().endsWith(".tar.gz")
                || realCandidate.getFileName().toString().endsWith(".tgz")) {
            Path tempDir = createTempWorkspace();
            try (InputStream in = Files.newInputStream(realCandidate)) {
                extractor.extractVerified(in, tempDir, snapshotRef.archiveChecksum(), snapshotRef.sizeBytes());
                return new TempWorkspace(tempDir);
            } catch (RuntimeException ex) {
                deleteQuietly(tempDir);
                throw ex;
            } catch (IOException ex) {
                deleteQuietly(tempDir);
                throw new ArtifactReadException("SNAPSHOT_READ_ERROR",
                        "Failed to open local snapshot archive: " + ex.getMessage(), false, ex);
            }
        }

        throw new ArtifactReadException("SNAPSHOT_UNSUPPORTED_FORMAT",
                "Local snapshot must be a directory or .tar.gz archive", false);
    }

    private Path resolveCandidate(String storagePath) {
        String cleaned = storagePath.trim();
        if (cleaned.startsWith("file://")) {
            cleaned = cleaned.substring("file://".length());
        }
        Path raw = Path.of(cleaned);
        if (allowedRoot == null) {
            return raw.toAbsolutePath().normalize();
        }
        Path resolved = raw.isAbsolute() ? raw.normalize() : allowedRoot.resolve(raw).normalize();
        if (!resolved.startsWith(allowedRoot)) {
            throw new ArtifactReadException("SNAPSHOT_PATH_FORBIDDEN",
                    "Local snapshot path escapes configured root", false);
        }
        return resolved;
    }

    private Path createTempWorkspace() {
        try {
            return Files.createTempDirectory("s2d-analyzer-local-");
        } catch (IOException ex) {
            throw new ArtifactReadException("WORKSPACE_CREATE_FAILED",
                    "Failed to create temp extraction workspace", true, ex);
        }
    }

    static void deleteQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    private record BorrowedWorkspace(Path root) implements ArtifactWorkspace {
        @Override
        public void close() {
            // Borrowed local directory: never delete source fixture data.
        }
    }

    static final class TempWorkspace implements ArtifactWorkspace {
        private final Path root;

        TempWorkspace(Path root) {
            this.root = root;
        }

        @Override
        public Path root() {
            return root;
        }

        @Override
        public void close() {
            deleteQuietly(root);
        }
    }
}
