package com.source2deploy.sourceservice.infrastructure.storage;

import com.source2deploy.sourceservice.application.port.output.ArtifactStoragePort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

/**
 * Multi-replica-safe scheduled job that removes expired snapshot archives (status = READY and expires_at < now())
 * from MinIO/S3 in bounded batches using FOR UPDATE SKIP LOCKED and marks each cleaned row as EXPIRED.
 */
@Component
public class SourceCleanupScheduler {

    private static final Logger log = LoggerFactory.getLogger(SourceCleanupScheduler.class);

    public record CleanupReport(int expiredCount, int failedCount) {}

    private record ExpiredCandidate(UUID id, String storagePath) {}

    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final ArtifactStoragePort artifactStoragePort;
    private final boolean enabled;
    private final int batchSize;

    public SourceCleanupScheduler(
            JdbcTemplate db,
            TransactionTemplate transactions,
            ArtifactStoragePort artifactStoragePort,
            @Value("${source.cleanup.enabled:true}") boolean enabled,
            @Value("${source.cleanup.batch-size:50}") int batchSize) {
        this.db = db;
        this.transactions = transactions;
        this.artifactStoragePort = artifactStoragePort;
        this.enabled = enabled;
        this.batchSize = Math.max(1, batchSize);
    }

    @Scheduled(fixedDelayString = "${source.cleanup.interval-ms:3600000}")
    public void scheduledCleanup() {
        if (!enabled) {
            return;
        }
        cleanupExpiredSnapshots();
    }

    public CleanupReport cleanupExpiredSnapshots() {
        List<ExpiredCandidate> candidates = db.query("""
                SELECT id, storage_path
                FROM sources
                WHERE status = 'READY'
                  AND expires_at IS NOT NULL
                  AND expires_at < now()
                ORDER BY expires_at ASC
                LIMIT ?
                """, (rs, i) -> new ExpiredCandidate(rs.getObject(1, UUID.class), rs.getString(2)), batchSize);

        int expired = 0;
        int failed = 0;
        for (ExpiredCandidate candidate : candidates) {
            Boolean cleaned = transactions.execute(tx -> {
                List<ExpiredCandidate> locked = db.query("""
                        SELECT id, storage_path
                        FROM sources
                        WHERE id = ?
                          AND status = 'READY'
                          AND expires_at IS NOT NULL
                          AND expires_at < now()
                        FOR UPDATE SKIP LOCKED
                        """, (rs, i) -> new ExpiredCandidate(rs.getObject(1, UUID.class), rs.getString(2)),
                        candidate.id());
                if (locked.isEmpty()) {
                    return null;
                }
                ExpiredCandidate current = locked.getFirst();
                try {
                    if (current.storagePath() != null && !current.storagePath().isBlank()) {
                        artifactStoragePort.deleteArtifact(current.storagePath());
                    }
                    db.update("""
                            UPDATE sources
                            SET status = 'EXPIRED',
                                updated_at = now(),
                                version = version + 1
                            WHERE id = ?
                            """, current.id());
                    log.info("Cleaned up expired source snapshot {}", current.id());
                    return Boolean.TRUE;
                } catch (Exception ex) {
                    log.warn("Failed to cleanup expired snapshot {}: {}", current.id(), ex.getMessage());
                    return Boolean.FALSE;
                }
            });
            if (Boolean.TRUE.equals(cleaned)) {
                expired++;
            } else if (Boolean.FALSE.equals(cleaned)) {
                failed++;
            }
        }
        return new CleanupReport(expired, failed);
    }
}
