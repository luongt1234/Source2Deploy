package com.source2deploy.analyzerservice.domain.detector;

import com.source2deploy.analyzerservice.domain.exception.ArtifactReadException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Deterministic, read-only index of a scanned repository workspace with a strict byte-read budget.
 */
public class RepositoryIndex {

    public static final int DEFAULT_MAX_FILE_READ_BYTES = 256 * 1024;      // 256 KiB per inspected text file
    public static final long DEFAULT_TOTAL_READ_BUDGET = 32L * 1024 * 1024; // 32 MiB static inspection budget

    private final Path root;
    private final List<String> allFiles;
    private final long totalReadBudget;
    private final AtomicLong bytesRead = new AtomicLong(0L);

    public RepositoryIndex(Path root, List<String> sortedRelativeFiles, long totalReadBudget) {
        this.root = root.toAbsolutePath().normalize();
        this.allFiles = Collections.unmodifiableList(sortedRelativeFiles);
        this.totalReadBudget = totalReadBudget;
    }

    public Path root() {
        return root;
    }

    public List<String> allFiles() {
        return allFiles;
    }

    public boolean isEmpty() {
        return allFiles.isEmpty();
    }

    public Optional<String> readText(String relativePath) {
        return readText(relativePath, DEFAULT_MAX_FILE_READ_BYTES);
    }

    public Optional<String> readText(String relativePath, int maxBytes) {
        if (relativePath == null || relativePath.isBlank()) {
            return Optional.empty();
        }
        Path target = root.resolve(relativePath).normalize();
        if (!target.startsWith(root) || !Files.isRegularFile(target) || Files.isSymbolicLink(target)) {
            return Optional.empty();
        }
        try (InputStream in = Files.newInputStream(target)) {
            byte[] buf = in.readNBytes(Math.max(1, maxBytes));
            long total = bytesRead.addAndGet(buf.length);
            if (total > totalReadBudget) {
                throw new ArtifactReadException("SCAN_BUDGET_EXCEEDED",
                        "Repository static analysis exceeded read budget (" + totalReadBudget + " bytes)", false);
            }
            return Optional.of(new String(buf, StandardCharsets.UTF_8));
        } catch (ArtifactReadException ex) {
            throw ex;
        } catch (IOException ex) {
            return Optional.empty();
        }
    }

    public AppView viewFor(String appRoot, Set<String> otherCandidateRoots) {
        String normalizedRoot = normalizeRoot(appRoot);
        List<String> scoped = allFiles.stream()
                .filter(path -> belongsToAppRoot(path, normalizedRoot, otherCandidateRoots))
                .toList();
        return new AppView(this, normalizedRoot, scoped);
    }

    private boolean belongsToAppRoot(String filePath, String appRoot, Set<String> otherCandidateRoots) {
        if (!".".equals(appRoot)) {
            String prefix = appRoot + "/";
            if (!filePath.startsWith(prefix)) {
                return false;
            }
        }
        for (String other : otherCandidateRoots) {
            if (other.equals(appRoot) || ".".equals(other)) {
                continue;
            }
            if (!".".equals(appRoot) && !other.startsWith(appRoot + "/")) {
                continue;
            }
            if (filePath.startsWith(other + "/")) {
                return false;
            }
        }
        return true;
    }

    public static String normalizeRoot(String appRoot) {
        if (appRoot == null || appRoot.isBlank() || "/".equals(appRoot.trim())) {
            return ".";
        }
        String cleaned = appRoot.trim().replace('\\', '/');
        while (cleaned.startsWith("./")) {
            cleaned = cleaned.substring(2);
        }
        while (cleaned.endsWith("/") && cleaned.length() > 1) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        return cleaned.isEmpty() ? "." : cleaned;
    }

    public static final class AppView {
        private final RepositoryIndex index;
        private final String appRoot;
        private final List<String> repoRelativeFiles;

        AppView(RepositoryIndex index, String appRoot, List<String> repoRelativeFiles) {
            this.index = index;
            this.appRoot = appRoot;
            this.repoRelativeFiles = Collections.unmodifiableList(repoRelativeFiles);
        }

        public String appRoot() {
            return appRoot;
        }

        public List<String> repoRelativeFiles() {
            return repoRelativeFiles;
        }

        public String toRepoPath(String appRelativePath) {
            String clean = appRelativePath.replace('\\', '/');
            if (".".equals(appRoot)) {
                return clean;
            }
            return appRoot + "/" + clean;
        }

        public String toAppRelativePath(String repoRelativePath) {
            if (".".equals(appRoot)) {
                return repoRelativePath;
            }
            String prefix = appRoot + "/";
            return repoRelativePath.startsWith(prefix) ? repoRelativePath.substring(prefix.length()) : repoRelativePath;
        }

        public boolean hasFile(String appRelativePath) {
            String repoPath = toRepoPath(appRelativePath);
            return repoRelativeFiles.contains(repoPath);
        }

        public Optional<String> readAppFile(String appRelativePath) {
            String repoPath = toRepoPath(appRelativePath);
            if (!repoRelativeFiles.contains(repoPath)) {
                return Optional.empty();
            }
            return index.readText(repoPath);
        }

        public Optional<String> readRepoFile(String repoRelativePath) {
            return index.readText(repoRelativePath);
        }

        public List<String> filesWithExtension(String... extensions) {
            return repoRelativeFiles.stream()
                    .filter(p -> {
                        for (String ext : extensions) {
                            if (p.endsWith(ext)) {
                                return true;
                            }
                        }
                        return false;
                    })
                    .toList();
        }
    }
}
