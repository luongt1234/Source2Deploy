package com.source2deploy.sourceservice.infrastructure.storage;

import com.source2deploy.sourceservice.application.port.output.ArtifactStoragePort;
import com.source2deploy.sourceservice.domain.model.SourceSnapshot;
import com.source2deploy.sourceservice.domain.model.SourceStatus;
import com.source2deploy.sourceservice.domain.repository.SourceRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * Job định kỳ dọn dẹp artifact quá hạn (expires_at < now()) trên MinIO/S3 và chuyển trạng thái sang EXPIRED.
 */
@Component
public class SourceCleanupScheduler {

    private static final Logger log = LoggerFactory.getLogger(SourceCleanupScheduler.class);

    private final SourceRepository sourceRepository;
    private final ArtifactStoragePort artifactStoragePort;

    public SourceCleanupScheduler(SourceRepository sourceRepository,
                                  ArtifactStoragePort artifactStoragePort) {
        this.sourceRepository = sourceRepository;
        this.artifactStoragePort = artifactStoragePort;
    }

    @Scheduled(fixedDelayString = "${source.cleanup.interval-ms:3600000}")
    @Transactional
    public void cleanupExpiredSnapshots() {
        List<SourceSnapshot> expired = sourceRepository.findByStatusAndExpiresAtBefore(
                SourceStatus.READY, Instant.now());
        for (SourceSnapshot snapshot : expired) {
            try {
                artifactStoragePort.deleteArtifact(snapshot.getStoragePath());
                snapshot.markExpired();
                sourceRepository.save(snapshot);
                log.info("Cleaned up expired source snapshot {}", snapshot.getId());
            } catch (Exception ex) {
                log.warn("Failed to cleanup expired snapshot {}: {}", snapshot.getId(), ex.getMessage());
            }
        }
    }
}
