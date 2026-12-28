package com.source2deploy.buildservice.infrastructure.runner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.buildservice.application.port.output.BuildRunner;
import com.source2deploy.common.registry.RegistryAccess;
import com.sun.net.httpserver.HttpServer;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class HarborRegistryTest {

    @Test
    void publishesToHarborWithBearerTokenRefreshOnMidPushExpiryAndRetentionCheck(@TempDir Path dir) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        UUID project = UUID.randomUUID();
        String repo = "source2deploy/" + project + "/api";
        String tag = "sha-aaaaaaaaaaaa-job-" + UUID.randomUUID();
        String builderCred = "robot$source2deploy+builder:write-secret";
        String readerCred = "robot$source2deploy+reader:read-secret";
        String builderBasic = "Basic " + Base64.getEncoder().encodeToString(builderCred.getBytes(StandardCharsets.UTF_8));
        String readerBasic = "Basic " + Base64.getEncoder().encodeToString(readerCred.getBytes(StandardCharsets.UTF_8));

        Path ociTar = createMinimalOciTar(mapper, dir.resolve("image.tar"));
        AtomicInteger issuedTokens = new AtomicInteger();
        AtomicBoolean expiredFirstToken = new AtomicBoolean(false);
        AtomicBoolean immutableEnabled = new AtomicBoolean(true);
        Map<String, byte[]> blobs = new ConcurrentHashMap<>();
        Map<String, String> tags = new ConcurrentHashMap<>();

        HttpServer harbor = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = harbor.getAddress().getPort();
        URI endpoint = URI.create("http://127.0.0.1:" + port);

        harbor.createContext("/service/token", ex -> {
            try (ex) {
                String auth = ex.getRequestHeaders().getFirst("Authorization");
                String role;
                if (builderBasic.equals(auth)) role = "write";
                else if (readerBasic.equals(auth)) role = "read";
                else {
                    ex.sendResponseHeaders(401, -1);
                    return;
                }
                int seq = issuedTokens.incrementAndGet();
                String token = role + "-token-" + seq;
                byte[] body = ("{\"token\":\"" + token + "\",\"expires_in\":300}").getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(200, body.length);
                ex.getResponseBody().write(body);
            }
        });

        harbor.createContext("/v2/", ex -> {
            try (ex) {
                String auth = ex.getRequestHeaders().getFirst("Authorization");
                String path = ex.getRequestURI().getPath();
                String method = ex.getRequestMethod();
                boolean isWrite = "POST".equals(method) || "PUT".equals(method);

                // Force token expiry right on PUT /manifests/<tag> to exercise automatic mid-push refresh
                if ("PUT".equals(method) && path.contains("/manifests/") && "Bearer write-token-1".equals(auth)
                        && expiredFirstToken.compareAndSet(false, true)) {
                    ex.getResponseHeaders().set("WWW-Authenticate",
                            "Bearer realm=\"http://127.0.0.1:" + port + "/service/token\",service=\"harbor-registry\",scope=\"repository:" + repo + ":pull,push\"");
                    ex.sendResponseHeaders(401, -1);
                    return;
                }
                if (auth == null || !auth.startsWith("Bearer ")) {
                    ex.getResponseHeaders().set("WWW-Authenticate",
                            "Bearer realm=\"http://127.0.0.1:" + port + "/service/token\",service=\"harbor-registry\",scope=\"repository:" + repo + ":pull,push\"");
                    ex.sendResponseHeaders(401, -1);
                    return;
                }
                if (isWrite && !auth.startsWith("Bearer write-token-")) {
                    ex.sendResponseHeaders(403, -1);
                    return;
                }
                if (path.endsWith("/blobs/uploads/") && "POST".equals(method)) {
                    ex.getResponseHeaders().set("Location", "/v2/" + repo + "/blobs/uploads/" + UUID.randomUUID());
                    ex.sendResponseHeaders(202, -1);
                } else if (path.contains("/blobs/uploads/") && "PUT".equals(method)) {
                    String query = ex.getRequestURI().getQuery();
                    String digest = query.substring(query.indexOf("digest=") + 7);
                    blobs.put(digest, ex.getRequestBody().readAllBytes());
                    ex.sendResponseHeaders(201, -1);
                } else if (path.contains("/blobs/") && "HEAD".equals(method)) {
                    String digest = path.substring(path.lastIndexOf('/') + 1);
                    if (blobs.containsKey(digest)) {
                        ex.getResponseHeaders().set("Docker-Content-Digest", digest);
                        ex.sendResponseHeaders(200, -1);
                    } else {
                        ex.sendResponseHeaders(404, -1);
                    }
                } else if (path.contains("/manifests/")) {
                    String ref = path.substring(path.lastIndexOf('/') + 1);
                    if ("HEAD".equals(method)) {
                        String d = tags.get(ref);
                        if (d != null) {
                            ex.getResponseHeaders().set("Docker-Content-Digest", d);
                            ex.sendResponseHeaders(200, -1);
                        } else {
                            ex.sendResponseHeaders(404, -1);
                        }
                    } else if ("PUT".equals(method)) {
                        byte[] manifest = ex.getRequestBody().readAllBytes();
                        String digest = sha256(manifest);
                        tags.put(ref, digest);
                        tags.put(digest, digest);
                        ex.getResponseHeaders().set("Docker-Content-Digest", digest);
                        ex.sendResponseHeaders(201, -1);
                    } else {
                        ex.sendResponseHeaders(405, -1);
                    }
                } else {
                    ex.sendResponseHeaders(404, -1);
                }
            }
        });

        harbor.createContext("/api/v2.0/projects/source2deploy/immutabletagrules", ex -> {
            try (ex) {
                if (!builderBasic.equals(ex.getRequestHeaders().getFirst("Authorization"))) {
                    ex.sendResponseHeaders(403, -1);
                    return;
                }
                byte[] body = (immutableEnabled.get()
                        ? "[{\"id\":1,\"action\":\"immutable\",\"disabled\":false,\"tag_selectors\":[{\"kind\":\"doublestar\",\"decoration\":\"matches\",\"pattern\":\"**\"}]}]"
                        : "[]").getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(200, body.length);
                ex.getResponseBody().write(body);
            }
        });

        harbor.start();
        try {
            String builderEncoded = RegistryAccess.credentials(endpoint, Files.writeString(dir.resolve(project + ".basic"), builderCred));
            String readerEncoded = RegistryAccess.credentials(endpoint, Files.writeString(dir.resolve("reader.basic"), readerCred));

            var context = mock(BuildRunner.Context.class);
            when(context.active()).thenReturn(true);
            var intent = new AtomicReference<BuildRunner.Intent>();
            when(context.intent()).thenAnswer(call -> intent.get());
            doAnswer(call -> { intent.set(call.getArgument(0)); return null; }).when(context).beforePush(any());

            OciRegistry writer = new OciRegistry(mapper, endpoint, null).withCredentials(builderEncoded);
            writer.verifyHarborRetention("source2deploy", builderEncoded);
            BuildRunner.Image image = writer.publish(ociTar, repo, tag, context, "harbor-ok");

            assertTrue(expiredFirstToken.get(), "Expected mid-push token expiry to be exercised");
            assertEquals(2, issuedTokens.get(), "Expected exactly 2 Bearer tokens (initial + mid-push refresh)");
            assertEquals("127.0.0.1:" + port + "/" + repo, image.repository());
            assertEquals(tags.get(tag), image.digest());

            // Read-only robot must be rejected with REGISTRY_ACCESS_DENIED on push
            Path roDir = Files.createDirectory(dir.resolve("ro"));
            Path roTar = createMinimalOciTar(mapper, roDir.resolve("image.tar"));
            var readOnlyContext = mock(BuildRunner.Context.class);
            when(readOnlyContext.active()).thenReturn(true);
            var roIntent = new AtomicReference<BuildRunner.Intent>();
            when(readOnlyContext.intent()).thenAnswer(call -> roIntent.get());
            doAnswer(call -> { roIntent.set(call.getArgument(0)); return null; }).when(readOnlyContext).beforePush(any());
            OciRegistry readOnly = new OciRegistry(mapper, endpoint, null).withCredentials(readerEncoded);
            var denied = assertThrows(BuildRunner.Failure.class,
                    () -> readOnly.publish(roTar, repo, tag + "-ro", readOnlyContext, ""));
            assertEquals("REGISTRY_ACCESS_DENIED", denied.getMessage());

            // Missing immutability rule must fail closed with HARBOR_RETENTION_UNVERIFIED
            immutableEnabled.set(false);
            var retentionFail = assertThrows(BuildRunner.Failure.class,
                    () -> writer.verifyHarborRetention("source2deploy", builderEncoded));
            assertEquals("HARBOR_RETENTION_UNVERIFIED", retentionFail.getMessage());
        } finally {
            harbor.stop(0);
        }
    }

    @Test
    void validatesHarborRunnerConfiguration(@TempDir Path dir) throws Exception {
        var config = new RunnerConfiguration();
        var s3 = mock(S3Client.class);
        var mapper = new ObjectMapper();
        // Missing credentials dir rejected
        assertThrows(IllegalArgumentException.class, () -> config.containerRunner(
                s3, mapper, "harbor", URI.create("https://harbor.example.test"), "snapshots", "builder", "source2deploy", "us-east-1"));

        // Non-HTTPS remote Harbor rejected
        var field = RunnerConfiguration.class.getDeclaredField("credentialsDir");
        field.setAccessible(true);
        field.set(config, dir.toAbsolutePath().toString());
        assertThrows(IllegalArgumentException.class, () -> config.containerRunner(
                s3, mapper, "harbor", URI.create("http://harbor.example.test"), "snapshots", "builder", "source2deploy", "us-east-1"));

        // Valid HTTPS Harbor accepted
        var runner = config.containerRunner(
                s3, mapper, "harbor", URI.create("https://harbor.example.test"), "snapshots", "builder", "source2deploy", "us-east-1");
        assertEquals("harbor", runner.mode());
    }

    private static Path createMinimalOciTar(ObjectMapper mapper, Path tarFile) throws Exception {
        byte[] cfg = "{\"architecture\":\"amd64\",\"os\":\"linux\"}".getBytes(StandardCharsets.UTF_8);
        String cfgDigest = sha256(cfg);
        byte[] layer = "fixture-layer-data".getBytes(StandardCharsets.UTF_8);
        String layerDigest = sha256(layer);
        byte[] manifest = mapper.writeValueAsBytes(Map.of(
                "schemaVersion", 2,
                "mediaType", "application/vnd.oci.image.manifest.v1+json",
                "config", Map.of("mediaType", "application/vnd.oci.image.config.v1+json", "digest", cfgDigest, "size", cfg.length),
                "layers", List.of(Map.of("mediaType", "application/vnd.oci.image.layer.v1.tar", "digest", layerDigest, "size", layer.length))));
        String manifestDigest = sha256(manifest);
        byte[] index = mapper.writeValueAsBytes(Map.of(
                "schemaVersion", 2,
                "manifests", List.of(Map.of("mediaType", "application/vnd.oci.image.manifest.v1+json",
                        "digest", manifestDigest, "size", manifest.length))));
        try (var tar = new TarArchiveOutputStream(Files.newOutputStream(tarFile))) {
            put(tar, "index.json", index);
            put(tar, "blobs/sha256/" + manifestDigest.substring(7), manifest);
            put(tar, "blobs/sha256/" + cfgDigest.substring(7), cfg);
            put(tar, "blobs/sha256/" + layerDigest.substring(7), layer);
        }
        return tarFile;
    }

    private static void put(TarArchiveOutputStream tar, String name, byte[] bytes) throws IOException {
        var entry = new TarArchiveEntry(name);
        entry.setSize(bytes.length);
        tar.putArchiveEntry(entry);
        tar.write(bytes);
        tar.closeArchiveEntry();
    }

    private static String sha256(byte[] data) {
        try {
            return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
