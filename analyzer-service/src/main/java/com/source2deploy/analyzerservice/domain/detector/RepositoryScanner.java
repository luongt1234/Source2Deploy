package com.source2deploy.analyzerservice.domain.detector;

import com.source2deploy.analyzerservice.domain.exception.ArtifactReadException;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Single-pass repository directory scanner producing a deterministically sorted {@link RepositoryIndex}.
 */
public class RepositoryScanner {

    public static final int DEFAULT_MAX_FILES = 20_000;

    private static final Set<String> IGNORED_DIRECTORIES = Set.of(
            ".git", "node_modules", "target", "build", "dist",
            ".venv", "venv", "env", "__pycache__", ".idea",
            ".gradle", ".next", "out", "coverage", ".mvn", ".pytest_cache"
    );

    private final int maxFiles;
    private final long readBudgetBytes;

    public RepositoryScanner() {
        this(DEFAULT_MAX_FILES, RepositoryIndex.DEFAULT_TOTAL_READ_BUDGET);
    }

    public RepositoryScanner(int maxFiles, long readBudgetBytes) {
        this.maxFiles = maxFiles;
        this.readBudgetBytes = readBudgetBytes;
    }

    public RepositoryIndex scan(Path workspaceRoot) {
        Path normalizedRoot = workspaceRoot.toAbsolutePath().normalize();
        if (!Files.isDirectory(normalizedRoot) || Files.isSymbolicLink(normalizedRoot)) {
            throw new ArtifactReadException("WORKSPACE_INVALID",
                    "Workspace root does not exist or is not a directory", false);
        }

        List<String> relativeFiles = new ArrayList<>();
        List<String> links = new ArrayList<>();
        try {
            Files.walkFileTree(normalizedRoot, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (!dir.equals(normalizedRoot)) {
                        if (attrs.isSymbolicLink()) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                        String name = dir.getFileName().toString();
                        if (IGNORED_DIRECTORIES.contains(name)) {
                            return FileVisitResult.SKIP_SUBTREE;
                        }
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (relativeFiles.size() + links.size() >= maxFiles) {
                        throw new ArtifactReadException("SCAN_QUOTA_EXCEEDED",
                                "Repository exceeds maximum indexed file count (" + maxFiles + ")", false);
                    }
                    if (attrs.isSymbolicLink()) {
                        links.add(normalizedRoot.relativize(file).toString().replace('\\', '/'));
                        return FileVisitResult.CONTINUE;
                    }
                    if (!attrs.isRegularFile()) {
                        return FileVisitResult.CONTINUE;
                    }
                    String rel = normalizedRoot.relativize(file).toString().replace('\\', '/');
                    relativeFiles.add(rel);
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (ArtifactReadException ex) {
            throw ex;
        } catch (IOException ex) {
            throw new ArtifactReadException("SCAN_FAILED",
                    "Failed to scan repository workspace: " + ex.getMessage(), false, ex);
        }

        Collections.sort(relativeFiles);
        return new RepositoryIndex(normalizedRoot, relativeFiles, readBudgetBytes, links);
    }
}
