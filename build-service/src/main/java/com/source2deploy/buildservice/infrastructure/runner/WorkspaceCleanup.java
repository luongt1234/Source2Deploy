package com.source2deploy.buildservice.infrastructure.runner;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.UUID;

@Component
public class WorkspaceCleanup {
    private final JdbcTemplate db;

    public WorkspaceCleanup(JdbcTemplate db) {
        this.db = db;
    }

    @Scheduled(fixedDelay = 3600000, scheduler = "buildScheduler")
    public void reap() throws IOException {
        try (var paths =
                Files.newDirectoryStream(
                        Path.of(System.getProperty("java.io.tmpdir")), "s2d-build-*")) {
            for (Path dir : paths) {
                try {
                    clean(dir, Instant.now().minusSeconds(3600));
                } catch (IOException ignored) {
                    /* another worker may be cleaning the same directory */
                }
            }
        }
    }

    void clean(Path dir, Instant cutoff) throws IOException {
        Path marker = dir.resolve(".s2d-job");
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)
                || !Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS)
                || Files.size(marker) != 36
                || Files.getLastModifiedTime(marker).toInstant().isAfter(cutoff)) return;
        UUID job;
        try {
            job = UUID.fromString(Files.readString(marker));
        } catch (IllegalArgumentException ex) {
            return;
        }
        Boolean inactive =
                db.queryForObject(
                        """
SELECT EXISTS (SELECT 1 FROM build_jobs WHERE id=? AND
  (status IN ('SUCCESS','CANCELLED','FAILED') OR lease_until<now()-interval '1 hour'))
""",
                        Boolean.class,
                        job);
        if (Boolean.TRUE.equals(inactive)) FileSystemUtils.deleteRecursively(dir);
    }
}
