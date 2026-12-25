package com.source2deploy.analyzerservice.infrastructure.storage;

import com.source2deploy.analyzerservice.domain.exception.ArtifactReadException;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

/**
 * Streaming .tar.gz extractor with strict Tar Slip, link/special-file, and decompression quota guards.
 */
public final class TarGzSafeExtractor {

    public static final int DEFAULT_MAX_ENTRIES = 10_000;
    public static final long DEFAULT_MAX_FILE_BYTES = 20L * 1024 * 1024;   // 20 MiB
    public static final long DEFAULT_MAX_TOTAL_BYTES = 200L * 1024 * 1024; // 200 MiB

    private final int maxEntries;
    private final long maxFileBytes;
    private final long maxTotalBytes;

    public TarGzSafeExtractor() {
        this(DEFAULT_MAX_ENTRIES, DEFAULT_MAX_FILE_BYTES, DEFAULT_MAX_TOTAL_BYTES);
    }

    public TarGzSafeExtractor(int maxEntries, long maxFileBytes, long maxTotalBytes) {
        this.maxEntries = maxEntries;
        this.maxFileBytes = maxFileBytes;
        this.maxTotalBytes = maxTotalBytes;
    }

    public Map<String,String> extractVerified(InputStream source, Path root, String checksum, Long size) throws IOException {
        if (checksum == null && size == null) {
            extract(source, root);
            return Map.of();
        }
        Path archive = Files.createTempFile("analysis-snapshot-", ".tgz");
        try {
            var sha = java.security.MessageDigest.getInstance("SHA-256");
            try (var out = Files.newOutputStream(archive)) {
                byte[] buf = new byte[8192];
                long count = 0;
                for (int n; (n = source.read(buf)) != -1;) {
                    count += n;
                    if (count > maxTotalBytes || (size != null && count > size)) {
                        throw new ArtifactReadException("SNAPSHOT_SIZE_INVALID", "Snapshot too large", false);
                    }
                    sha.update(buf, 0, n);
                    out.write(buf, 0, n);
                }
                if (size != null && count != size) {
                    throw new ArtifactReadException("SNAPSHOT_SIZE_INVALID", "Snapshot size mismatch", false);
                }
            }
            if (checksum != null && !java.util.HexFormat.of().formatHex(sha.digest()).equalsIgnoreCase(checksum)) {
                throw new ArtifactReadException("SNAPSHOT_CHECKSUM_MISMATCH", "Invalid snapshot checksum", false);
            }
            try (var input = Files.newInputStream(archive)) {
                var index = extract(input, root);
                return checksum != null && size != null ? index : Map.of();
            }
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        } finally {
            Files.deleteIfExists(archive);
        }
    }

    public Map<String,String> extract(InputStream rawStream, Path destinationRoot) {
        var index = new TreeMap<String,String>();
        boolean canonical = true;
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
        Path normalizedRoot = destinationRoot.toAbsolutePath().normalize();
        int entryCount = 0;
        long totalBytesWritten = 0L;
        byte[] buffer = new byte[8192];

        try (BufferedInputStream buffered = new BufferedInputStream(rawStream);
             GzipCompressorInputStream gzipIn = new GzipCompressorInputStream(buffered);
             TarArchiveInputStream tarIn = new TarArchiveInputStream(gzipIn)) {

            TarArchiveEntry entry;
            while ((entry = tarIn.getNextEntry()) != null) {
                entryCount++;
                if (entryCount > maxEntries) {
                    throw new ArtifactReadException("ARCHIVE_QUOTA_EXCEEDED",
                            "Archive exceeds maximum allowed entry count (" + maxEntries + ")", false);
                }

                if (entry.isSymbolicLink() || entry.isLink()
                        || (!entry.isDirectory() && !entry.isFile())) {
                    throw new ArtifactReadException("ARCHIVE_UNSAFE_ENTRY",
                            "Archive contains unsupported entry type (symlink/hardlink/special file): " + entry.getName(),
                            false);
                }

                String rawName = entry.getName();
                if (rawName == null || rawName.isBlank()) {
                    canonical = false;
                    continue;
                }
                if (rawName.startsWith("/") || rawName.startsWith("\\") || rawName.contains("\u0000")) {
                    throw new ArtifactReadException("ARCHIVE_PATH_TRAVERSAL",
                            "Archive entry uses an absolute or invalid path: " + rawName, false);
                }

                Path target = normalizedRoot.resolve(rawName).normalize();
                if (!target.startsWith(normalizedRoot)) {
                    throw new ArtifactReadException("ARCHIVE_PATH_TRAVERSAL",
                            "Archive entry escapes extraction root: " + rawName, false);
                }

                String relative = normalizedRoot.relativize(target).toString().replace('\\','/');
                String name = entry.isDirectory() && rawName.endsWith("/")
                        ? rawName.substring(0,rawName.length()-1) : rawName;
                if (!name.equals(relative) || name.contains("\\") || name.contains(":")
                        || entry.isSparse() || index.containsKey(relative)) canonical = false;
                if (entry.isDirectory()) {
                    index.put(relative,"dir");
                    Files.createDirectories(target);
                } else {
                    Path parent = target.getParent();
                    if (parent != null) {
                        Files.createDirectories(parent);
                    }
                    sha.reset();
                    long fileBytesWritten = 0L;
                    try (OutputStream out = Files.newOutputStream(target)) {
                        int read;
                        while ((read = tarIn.read(buffer)) != -1) {
                            fileBytesWritten += read;
                            totalBytesWritten += read;
                            if (fileBytesWritten > maxFileBytes) {
                                throw new ArtifactReadException("ARCHIVE_QUOTA_EXCEEDED",
                                        "Archive entry exceeds max file size (" + maxFileBytes + " bytes): " + rawName,
                                        false);
                            }
                            if (totalBytesWritten > maxTotalBytes) {
                                throw new ArtifactReadException("ARCHIVE_QUOTA_EXCEEDED",
                                        "Archive exceeds max total decompressed size (" + maxTotalBytes + " bytes)",
                                        false);
                            }
                            sha.update(buffer, 0, read);
                            out.write(buffer, 0, read);
                        }
                    }
                    // Use the archive mode. Windows extraction does not preserve POSIX execute bits.
                    index.put(relative, ((entry.getMode() & 0111) != 0 ? "x" : "f") + HexFormat.of().formatHex(sha.digest()));
                }
            }
            return canonical ? java.util.Collections.unmodifiableMap(index) : Map.of();
        } catch (ArtifactReadException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new ArtifactReadException("ARCHIVE_CORRUPT",
                    "Failed to extract .tar.gz snapshot archive: " + ex.getMessage(), false, ex);
        }
    }
}
