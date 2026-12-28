package com.source2deploy.analyzerservice.domain.detector;

import com.source2deploy.analyzerservice.domain.exception.ArtifactReadException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/**
 * Deterministic, read-only index of a scanned repository workspace with a strict byte-read budget.
 */
public class RepositoryIndex {

    public static final int DEFAULT_MAX_FILE_READ_BYTES = 256 * 1024;      // 256 KiB per inspected text file
    public static final long DEFAULT_TOTAL_READ_BUDGET = 32L * 1024 * 1024; // 32 MiB static inspection budget

    private final Path root;
    private final List<String> allFiles;
    private final List<String> links;
    private final long totalReadBudget;
    private final AtomicLong bytesRead = new AtomicLong(0L);

    public RepositoryIndex(Path root, List<String> sortedRelativeFiles, long totalReadBudget) {
        this(root, sortedRelativeFiles, totalReadBudget, List.of());
    }

    RepositoryIndex(Path root, List<String> sortedRelativeFiles, long totalReadBudget, List<String> links) {
        this.links = List.copyOf(links);
        this.root = root.toAbsolutePath().normalize();
        this.allFiles = Collections.unmodifiableList(sortedRelativeFiles);
        this.totalReadBudget = totalReadBudget;
    }

    boolean hasLink(String context, String dockerfile) {
        return links.stream().anyMatch(link -> SnapshotPaths.contains(context, link)
                || SnapshotPaths.contains(link, context)
                || (dockerfile != null && SnapshotPaths.contains(link, dockerfile)));
    }

    boolean containsFile(String path) {
        return Collections.binarySearch(allFiles, path) >= 0;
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
        String requested = normalizeRoot(appRoot);
        var roots = new HashSet<>(otherCandidateRoots);
        roots.add(requested);
        return viewsFor(roots).stream().filter(v -> requested.equals(v.appRoot())).findFirst().orElseThrow();
    }

    /** Assign files to the closest enclosing project without rescanning the index for each root. */
    public List<AppView> viewsFor(Set<String> roots) {
        var groups = new LinkedHashMap<String, List<String>>();
        roots.forEach(root -> groups.put(root, new ArrayList<>()));
        for (String file : allFiles) {
            int slash = file.lastIndexOf('/');
            while (true) {
                String parent = slash < 0 ? "." : file.substring(0, slash);
                var files = groups.get(parent);
                if (files != null) {
                    files.add(file);
                    break;
                }
                if (slash < 0) break;
                slash = file.lastIndexOf('/', slash - 1);
            }
        }
        Set<String> snapshotRoots = Set.copyOf(roots);
        return groups.entrySet().stream().map(e -> new AppView(this, e.getKey(), e.getValue(), snapshotRoots)).toList();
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
        private final Set<String> allRoots;
        private MavenPom pom;
        private DotNetProject dotNet;

        MavenPom mavenPom() {
            if (pom == null) pom = MavenPom.parse(readAppFile("pom.xml").orElse(""));
            return pom;
        }

        DotNetProject dotNetProject() {
            if (dotNet == null) {
                var proj = filesWithExtension(".csproj", ".fsproj", ".vbproj").stream()
                        .filter(path -> !toAppRelativePath(path).contains("/"))
                        .sorted().findFirst();
                dotNet = proj.flatMap(this::readRepoFile).map(DotNetProject::parse).orElseGet(DotNetProject::empty);
            }
            return dotNet;
        }

        AppView(RepositoryIndex index, String appRoot, List<String> repoRelativeFiles, Set<String> allRoots) {
            this.index = index;
            this.appRoot = appRoot;
            this.repoRelativeFiles = Collections.unmodifiableList(repoRelativeFiles);
            this.allRoots = allRoots;
        }

        public Optional<String> findAncestorFile(String fileName) {
            String dir = appRoot;
            while (!".".equals(dir)) {
                dir = SnapshotPaths.parent(dir);
                String candidate = ".".equals(dir) ? fileName : dir + "/" + fileName;
                if (index.containsFile(candidate)) return Optional.of(candidate);
            }
            return Optional.empty();
        }

        public boolean hasChildRootMatching(Predicate<String> predicate) {
            for (String candidate : allRoots) {
                if (!candidate.equals(appRoot) && SnapshotPaths.contains(appRoot, candidate) && predicate.test(candidate)) {
                    return true;
                }
            }
            return false;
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

        public boolean isTestSource(String repoPath) {
            String path = "/" + toAppRelativePath(repoPath);
            return path.contains("/test/") || path.contains("/tests/") || path.contains("/__tests__/")
                    || path.contains("/src/integrationTest/") || path.contains(".spec.") || path.contains(".test.")
                    || path.endsWith("_test.py") || path.endsWith("_test.go")
                    || path.substring(path.lastIndexOf('/') + 1).startsWith("test_");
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
