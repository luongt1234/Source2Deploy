package com.source2deploy.buildservice.infrastructure.runner;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.*;
import java.time.Instant;
import java.util.UUID;

class WorkspaceCleanupTest {
    @Test
    void removesOnlyOldInactiveOwnedDirectories(@TempDir Path tmp) throws Exception {
        var db = mock(JdbcTemplate.class);
        var clean = new WorkspaceCleanup(db);
        UUID job = UUID.randomUUID();
        Path dir = Files.createDirectory(tmp.resolve("s2d-build-1"));
        clean.clean(dir, Instant.MAX);
        assertTrue(Files.exists(dir));
        Files.writeString(dir.resolve(".s2d-job"), job.toString());
        clean.clean(dir, Instant.EPOCH);
        verifyNoInteractions(db);
        when(db.queryForObject(anyString(), eq(Boolean.class), eq(job))).thenReturn(false, true);
        clean.clean(dir, Instant.MAX);
        assertTrue(Files.exists(dir));
        clean.clean(dir, Instant.MAX);
        assertFalse(Files.exists(dir));
    }
}
