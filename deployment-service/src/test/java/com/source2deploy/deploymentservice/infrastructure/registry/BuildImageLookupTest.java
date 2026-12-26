package com.source2deploy.deploymentservice.infrastructure.registry;

import com.source2deploy.deploymentservice.domain.model.ReleaseGroup;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BuildImageLookupTest {
    @Test
    void authenticatesPerProjectAndFailsClosedWhenCredentialsMissingOrInvalid(@TempDir Path dir) throws Exception {
        var project = UUID.randomUUID();
        var otherProject = UUID.randomUUID();
        var group = mock(ReleaseGroup.class);
        when(group.id()).thenReturn(UUID.randomUUID());
        when(group.projectId()).thenReturn(project);
        when(group.commitHash()).thenReturn("a".repeat(40));
        when(group.manifestVersion()).thenReturn(1L);
        when(group.fetchCommandId()).thenReturn(UUID.randomUUID());

        var expectedAuth = "Basic " + Base64.getEncoder()
                .encodeToString("reader:s3cr3t-pass".getBytes(StandardCharsets.UTF_8));
        var digest = "sha256:" + "e".repeat(64);
        var path = "source2deploy/" + project + "/api";
        var count = new AtomicInteger();

        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var authority = "127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/v2/" + path + "/manifests/" + digest, exchange -> {
            try (exchange) {
                count.incrementAndGet();
                var auth = exchange.getRequestHeaders().getFirst("Authorization");
                if (!expectedAuth.equals(auth)) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                exchange.getResponseHeaders().add("Docker-Content-Digest", digest);
                exchange.sendResponseHeaders("HEAD".equals(exchange.getRequestMethod()) ? 200 : 405, -1);
            }
        });
        server.start();
        try {
            var child = new ReleaseGroup.Child(UUID.randomUUID(), "api", "BUILD_SUCCEEDED", UUID.randomUUID(),
                    authority + "/" + path, digest, null, 1, List.of());

            // Anonymous lookup rejected by authenticated registry
            var anon = new BuildImageLookup("http://" + authority, "source2deploy", project + "@" + group.commitHash());
            assertFalse(anon.available(group, child));
            assertEquals(1, count.get());

            // Missing credential file fails closed without hitting registry
            var trust = Files.createDirectory(dir.resolve("trust"));
            Files.writeString(trust.resolve(otherProject + ".basic"), "reader:s3cr3t-pass\n");
            var authed = new BuildImageLookup("http://" + authority, "source2deploy",
                    project + "@" + group.commitHash(), trust.toString());
            assertFalse(authed.available(group, child));
            assertEquals(1, count.get());

            // Relative trust directory fails closed without hitting registry
            var relative = new BuildImageLookup("http://" + authority, "source2deploy",
                    project + "@" + group.commitHash(), "relative/trust");
            assertFalse(relative.available(group, child));
            assertEquals(1, count.get());

            // Malformed credential file fails closed without hitting registry
            Files.writeString(trust.resolve(project + ".basic"), "invalid-no-colon");
            assertFalse(authed.available(group, child));
            assertEquals(1, count.get());

            // Valid per-project reader credentials succeed
            Files.writeString(trust.resolve(project + ".basic"), "reader:s3cr3t-pass\n");
            assertTrue(authed.available(group, child));
            assertEquals(2, count.get());

            // Wrong password rejected with 401
            Files.writeString(trust.resolve(project + ".basic"), "reader:wrong-pass");
            assertFalse(authed.available(group, child));
            assertEquals(3, count.get());

            // Non-loopback HTTP endpoint rejected without hitting network
            var insecure = new BuildImageLookup("http://registry.example.test", "source2deploy",
                    project + "@" + group.commitHash(), trust.toString());
            var remoteChild = new ReleaseGroup.Child(UUID.randomUUID(), "api", "BUILD_SUCCEEDED", UUID.randomUUID(),
                    "registry.example.test/" + path, digest, null, 1, List.of());
            assertFalse(insecure.available(group, remoteChild));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void exchangesHarborBearerTokenWhenRegistryChallenges(@TempDir Path dir) throws Exception {
        var project = UUID.randomUUID();
        var group = mock(ReleaseGroup.class);
        when(group.id()).thenReturn(UUID.randomUUID());
        when(group.projectId()).thenReturn(project);
        when(group.commitHash()).thenReturn("f".repeat(40));
        when(group.manifestVersion()).thenReturn(1L);
        when(group.fetchCommandId()).thenReturn(UUID.randomUUID());

        var digest = "sha256:" + "f".repeat(64);
        var path = "source2deploy/" + project + "/api";
        var expectedBasic = "Basic " + Base64.getEncoder()
                .encodeToString("robot$source2deploy+reader:secret".getBytes(StandardCharsets.UTF_8));

        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var authority = "127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/service/token", ex -> {
            try (ex) {
                if (!expectedBasic.equals(ex.getRequestHeaders().getFirst("Authorization"))) {
                    ex.sendResponseHeaders(401, -1);
                    return;
                }
                byte[] body = "{\"token\":\"harbor-read-jwt\",\"expires_in\":120}".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(200, body.length);
                ex.getResponseBody().write(body);
            }
        });
        server.createContext("/v2/" + path + "/manifests/" + digest, ex -> {
            try (ex) {
                if (!"Bearer harbor-read-jwt".equals(ex.getRequestHeaders().getFirst("Authorization"))) {
                    ex.getResponseHeaders().set("WWW-Authenticate",
                            "Bearer realm=\"http://" + authority + "/service/token\",service=\"harbor-registry\",scope=\"repository:" + path + ":pull\"");
                    ex.sendResponseHeaders(401, -1);
                    return;
                }
                ex.getResponseHeaders().set("Docker-Content-Digest", digest);
                ex.sendResponseHeaders(200, -1);
            }
        });
        server.start();
        try {
            var trust = Files.createDirectory(dir.resolve("harbor-trust"));
            Files.writeString(trust.resolve(project + ".basic"), "robot$source2deploy+reader:secret\n");
            var lookup = new BuildImageLookup("http://" + authority, "source2deploy",
                    project + "@" + group.commitHash(), trust.toString());
            var child = new ReleaseGroup.Child(UUID.randomUUID(), "api", "BUILD_SUCCEEDED", UUID.randomUUID(),
                    authority + "/" + path, digest, null, 1, List.of());
            assertTrue(lookup.available(group, child));
        } finally {
            server.stop(0);
        }
    }
}
