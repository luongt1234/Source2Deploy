package com.source2deploy.sourceservice;

import com.source2deploy.sourceservice.application.port.output.ArtifactStoragePort;
import com.source2deploy.sourceservice.infrastructure.storage.SourceCleanupScheduler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Files;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "source.cleanup.enabled=false"
})
class SourceCleanupSchedulerIntegrationTest {

    @Container
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry) throws Exception {
        var keyFile = Files.createTempFile("source-cleanup-test-", ".key");
        Files.writeString(keyFile, "b".repeat(64));
        keyFile.toFile().deleteOnExit();
        registry.add("spring.datasource.url", pg::getJdbcUrl);
        registry.add("spring.datasource.username", pg::getUsername);
        registry.add("spring.datasource.password", pg::getPassword);
        registry.add("security.gateway.key-file", keyFile::toString);
    }

    @Autowired JdbcTemplate db;
    @Autowired SourceCleanupScheduler cleanupScheduler;
    @MockBean ArtifactStoragePort storage;
    @MockBean KafkaTemplate<String, Object> kafka;

    @Test
    void deletesExpiredReadySnapshotsLeavesActiveOnesUntouchedAndIsolatesStorageFailures() {
        UUID projectId = UUID.randomUUID();
        UUID expiredOk = UUID.randomUUID();
        UUID expiredFail = UUID.randomUUID();
        UUID activeFuture = UUID.randomUUID();
        UUID noExpiry = UUID.randomUUID();
        UUID alreadyFailed = UUID.randomUUID();

        insertSnapshot(expiredOk, projectId, "READY", "s3://bucket/expired-ok.tar.gz", "now() - interval '2 hours'");
        insertSnapshot(expiredFail, projectId, "READY", "s3://bucket/expired-fail.tar.gz", "now() - interval '1 hour'");
        insertSnapshot(activeFuture, projectId, "READY", "s3://bucket/active-future.tar.gz", "now() + interval '12 hours'");
        insertSnapshot(noExpiry, projectId, "READY", "s3://bucket/no-expiry.tar.gz", "NULL");
        insertSnapshot(alreadyFailed, projectId, "FAILED", "s3://bucket/already-failed.tar.gz", "now() - interval '3 hours'");

        doThrow(new RuntimeException("MinIO temporary 503"))
                .when(storage).deleteArtifact("s3://bucket/expired-fail.tar.gz");

        var report = cleanupScheduler.cleanupExpiredSnapshots();
        assertEquals(1, report.expiredCount());
        assertEquals(1, report.failedCount());

        verify(storage).deleteArtifact("s3://bucket/expired-ok.tar.gz");
        verify(storage).deleteArtifact("s3://bucket/expired-fail.tar.gz");
        verify(storage, never()).deleteArtifact("s3://bucket/active-future.tar.gz");
        verify(storage, never()).deleteArtifact("s3://bucket/no-expiry.tar.gz");
        verify(storage, never()).deleteArtifact("s3://bucket/already-failed.tar.gz");

        assertEquals("EXPIRED", statusOf(expiredOk));
        assertEquals("READY", statusOf(expiredFail));
        assertEquals("READY", statusOf(activeFuture));
        assertEquals("READY", statusOf(noExpiry));
        assertEquals("FAILED", statusOf(alreadyFailed));

        // When MinIO recovers, the previously failed snapshot is cleaned up on the next run
        reset(storage);
        var secondReport = cleanupScheduler.cleanupExpiredSnapshots();
        assertEquals(1, secondReport.expiredCount());
        assertEquals(0, secondReport.failedCount());
        verify(storage).deleteArtifact("s3://bucket/expired-fail.tar.gz");
        assertEquals("EXPIRED", statusOf(expiredFail));
    }

    private void insertSnapshot(UUID id, UUID projectId, String status, String storagePath, String expiresSql) {
        db.update("""
                INSERT INTO sources (id, project_id, repository_url, branch, status, storage_type, storage_path, expires_at)
                VALUES (?, ?, 'https://github.com/example/app.git', 'main', ?, 'S3', ?, %s)
                """.formatted(expiresSql), id, projectId, status, storagePath);
    }

    private String statusOf(UUID id) {
        return db.queryForObject("SELECT status FROM sources WHERE id = ?", String.class, id);
    }
}
