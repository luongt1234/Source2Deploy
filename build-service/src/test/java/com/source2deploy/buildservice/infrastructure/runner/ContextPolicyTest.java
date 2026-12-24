package com.source2deploy.buildservice.infrastructure.runner;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.GZIPOutputStream;
import org.apache.commons.compress.archivers.tar.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ContextPolicyTest {
    @Test
    void exclusionsApplyBeforeDockerWithoutIgnoreFile(@TempDir Path dir) throws Exception {
        var denied = List.of(".env", "app/.Env.production", "nested/x.pem", ".git/config", "a/b/.ssh/id_rsa",
                "gateway-secrets/token", "a/.npmrc", "app/.aws/credentials", "k.p12", "keys/db.key");
        var kept = List.of("Dockerfile", "app/src/Data.java", "app/environment.yaml", ".dockerignore");
        var files = new ArrayList<>(denied);
        files.addAll(kept);
        var archive = dir.resolve("source.tgz");
        try (var tar = new TarArchiveOutputStream(new GZIPOutputStream(Files.newOutputStream(archive)))) {
            for (String file : files) {
                var entry = new TarArchiveEntry(file);
                entry.setSize(1);
                tar.putArchiveEntry(entry);
                tar.write(42);
                tar.closeArchiveEntry();
            }
        }
        var root = dir.resolve("repo");
        SnapshotReader.extract(archive, root, () -> true);
        denied.forEach(name -> assertFalse(Files.exists(root.resolve(name)), name));
        kept.forEach(name -> assertTrue(Files.isRegularFile(root.resolve(name)), name));
    }

    @Test
    void rejectsRenamedKeysAcrossChunkBoundaries(@TempDir Path dir) {
        String body = "x".repeat(32765) + "-----BEGIN " + "OPENSSH PRIVATE KEY-----";
        var failure = assertThrows(com.source2deploy.buildservice.application.port.output.BuildRunner.Failure.class,
                () -> ContextPolicy.copy(new java.io.ByteArrayInputStream(body.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                        dir.resolve("fixture.txt")));
        assertEquals("SENSITIVE_BUILD_INPUT", failure.getMessage());
    }

    @Test
    void builderHasNoHostMountAndHasResourceLimits() {
        var args = IsolatedBuilder.command("test", Map.of());
        assertTrue(args.containsAll(List.of("--network=none", "--read-only", "--memory=3g", "--cpus=2",
                "--pids-limit=512", "--pull=never", "--rm", "--user=1000:1000")));
        assertFalse(args.contains("--privileged"));
        assertFalse(args.contains("--volume"));
        assertFalse(args.contains("--mount"));
    }
}
