package com.source2deploy.analyzerservice;

import com.source2deploy.analyzerservice.application.port.output.SourceArtifactReaderPort;
import com.source2deploy.analyzerservice.domain.exception.ArtifactReadException;
import com.source2deploy.analyzerservice.infrastructure.storage.LocalSourceArtifactReader;
import com.source2deploy.analyzerservice.infrastructure.storage.TarGzSafeExtractor;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SourceArtifactReaderTest {
    @Test
    void verifiesCompressedBytesBeforeExtraction(@TempDir Path dest) throws Exception {
        byte[] archive = createTarGz("Dockerfile", "FROM scratch", false);
        String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(archive));
        var reader = new TarGzSafeExtractor();
        assertThrows(ArtifactReadException.class, () -> reader.extractVerified(new ByteArrayInputStream(archive), dest, "bad", null));
        assertThrows(ArtifactReadException.class, () -> reader.extractVerified(new ByteArrayInputStream(archive), dest, hash, 1L));
        assertFalse(Files.exists(dest.resolve("Dockerfile")));
        reader.extractVerified(new ByteArrayInputStream(archive), dest, hash, (long) archive.length);
        assertTrue(Files.exists(dest.resolve("Dockerfile")));
    }


    @Test
    void shouldPreserveLocalFixtureOnClose(@TempDir Path root) throws IOException {
        Path fixture = root.resolve("snap-1");
        Files.createDirectories(fixture);
        Files.writeString(fixture.resolve("Dockerfile"), "FROM alpine:3.20\nEXPOSE 8080\n");

        LocalSourceArtifactReader reader = new LocalSourceArtifactReader(root, new TarGzSafeExtractor());
        SourceArtifactReaderPort.SnapshotRef ref = new SourceArtifactReaderPort.SnapshotRef(
                UUID.randomUUID(), UUID.randomUUID(), "abc123", fixture.toString());

        try (SourceArtifactReaderPort.ArtifactWorkspace ws = reader.open(ref)) {
            assertTrue(Files.exists(ws.root().resolve("Dockerfile")));
        }
        assertTrue(Files.exists(fixture.resolve("Dockerfile")), "Local fixture must remain intact after close");
    }

    @Test
    void verifiedArchiveCannotBeReplacedWithAnUnverifiedDirectory(@TempDir Path root) {
        var reader = new LocalSourceArtifactReader(root, new TarGzSafeExtractor());
        var ref = new SourceArtifactReaderPort.SnapshotRef(UUID.randomUUID(), UUID.randomUUID(),
                "a".repeat(40), root.toString(), "b".repeat(64), 10L);
        assertEquals("SNAPSHOT_ARCHIVE_REQUIRED",
                assertThrows(ArtifactReadException.class, () -> reader.open(ref)).getErrorCode());
    }

    @Test
    void shouldExtractLocalTarGzAndCleanupTempOnClose(@TempDir Path root) throws IOException {
        byte[] archiveBytes = createTarGz("Dockerfile", "FROM alpine\nEXPOSE 8080\n", false);
        Path archivePath = root.resolve("snapshot.tar.gz");
        Files.write(archivePath, archiveBytes);

        LocalSourceArtifactReader reader = new LocalSourceArtifactReader(root, new TarGzSafeExtractor());
        Path extractedDir;
        try (SourceArtifactReaderPort.ArtifactWorkspace ws = reader.open(
                new SourceArtifactReaderPort.SnapshotRef(UUID.randomUUID(), UUID.randomUUID(), "abc", archivePath.toString()))) {
            extractedDir = ws.root();
            assertTrue(Files.exists(extractedDir.resolve("Dockerfile")));
        }
        assertFalse(Files.exists(extractedDir), "Temp extracted workspace must be deleted on close");
    }

    @Test
    void shouldRejectTarSlipAndSymlinksAndQuota(@TempDir Path dest) throws IOException {
        TarGzSafeExtractor extractor = new TarGzSafeExtractor(100, 1024, 2048);

        byte[] tarSlip = createTarGz("../escape.txt", "bad", false);
        ArtifactReadException slipEx = assertThrows(ArtifactReadException.class,
                () -> extractor.extract(new ByteArrayInputStream(tarSlip), dest));
        assertEquals("ARCHIVE_PATH_TRAVERSAL", slipEx.getErrorCode());

        byte[] symlinkArchive = createTarGz("link.txt", "target", true);
        ArtifactReadException symEx = assertThrows(ArtifactReadException.class,
                () -> extractor.extract(new ByteArrayInputStream(symlinkArchive), dest));
        assertEquals("ARCHIVE_UNSAFE_ENTRY", symEx.getErrorCode());

        byte[] oversized = createTarGz("big.txt", "x".repeat(3000), false);
        ArtifactReadException quotaEx = assertThrows(ArtifactReadException.class,
                () -> extractor.extract(new ByteArrayInputStream(oversized), dest));
        assertEquals("ARCHIVE_QUOTA_EXCEEDED", quotaEx.getErrorCode());
    }

    @Test
    void shouldRejectLocalPathEscapingAllowedRoot(@TempDir Path root) {
        LocalSourceArtifactReader reader = new LocalSourceArtifactReader(root.resolve("allowed"), new TarGzSafeExtractor());
        ArtifactReadException ex = assertThrows(ArtifactReadException.class, () ->
                reader.open(new SourceArtifactReaderPort.SnapshotRef(
                        UUID.randomUUID(), UUID.randomUUID(), "abc", "../outside")));
        assertEquals("SNAPSHOT_PATH_FORBIDDEN", ex.getErrorCode());
    }

    private byte[] createTarGz(String entryName, String content, boolean symlink) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (GzipCompressorOutputStream gzip = new GzipCompressorOutputStream(baos);
             TarArchiveOutputStream tar = new TarArchiveOutputStream(gzip)) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            if (symlink) {
                TarArchiveEntry entry = new TarArchiveEntry(entryName, TarArchiveEntry.LF_SYMLINK);
                entry.setLinkName(content);
                tar.putArchiveEntry(entry);
                tar.closeArchiveEntry();
            } else {
                byte[] data = content.getBytes(StandardCharsets.UTF_8);
                TarArchiveEntry entry = new TarArchiveEntry(entryName);
                entry.setSize(data.length);
                tar.putArchiveEntry(entry);
                tar.write(data);
                tar.closeArchiveEntry();
            }
        }
        return baos.toByteArray();
    }
}
