package com.source2deploy.common.registry;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RegistryAccessTest {

    @Test
    void acceptsHarborRobotCredentialsAndRejectsCrossOriginBearerRealm(@TempDir Path dir) throws Exception {
        URI endpoint = URI.create("https://harbor.example.test");
        Path cred = Files.writeString(dir.resolve("robot.basic"), "robot$source2deploy+reader:secret-token-123\n");
        String encoded = RegistryAccess.credentials(endpoint, cred);
        assertEquals("robot$source2deploy+reader:secret-token-123",
                new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8));

        URI valid = RegistryAccess.parseBearerChallenge(endpoint,
                "Bearer realm=\"https://harbor.example.test/service/token\",service=\"harbor-registry\",scope=\"repository:source2deploy/api:pull\"");
        assertEquals("https://harbor.example.test/service/token?service=harbor-registry&scope=repository%3Asource2deploy%2Fapi%3Apull",
                valid.toString());

        // Cross-origin realm must be rejected to prevent leaking Basic credentials
        assertThrows(IOException.class, () -> RegistryAccess.parseBearerChallenge(endpoint,
                "Bearer realm=\"https://evil.example.test/service/token\",service=\"harbor-registry\""));
        assertThrows(IOException.class, () -> RegistryAccess.parseBearerChallenge(endpoint,
                "Bearer realm=\"http://harbor.example.test/service/token\",service=\"harbor-registry\""));
        assertThrows(IOException.class, () -> RegistryAccess.parseBearerChallenge(endpoint,
                "Bearer realm=\"https://harbor.example.test:8443/service/token\",service=\"harbor-registry\""));
    }

    @Test
    void matchesDigestViaHarborBearerChallengeAndVerifiesRetentionAndArtifact(@TempDir Path dir) throws Exception {
        UUID project = UUID.randomUUID();
        String repo = "source2deploy/" + project + "/api";
        String digest = "sha256:" + "a".repeat(64);
        String robotCred = "robot$source2deploy+reader:harbor-secret";
        String expectedBasic = "Basic " + Base64.getEncoder().encodeToString(robotCred.getBytes(StandardCharsets.UTF_8));
        AtomicInteger tokenRequests = new AtomicInteger();
        var immutableEnabled = new java.util.concurrent.atomic.AtomicBoolean(true);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        int port = server.getAddress().getPort();
        URI endpoint = URI.create("http://127.0.0.1:" + port);

        server.createContext("/service/token", ex -> {
            try (ex) {
                tokenRequests.incrementAndGet();
                if (!expectedBasic.equals(ex.getRequestHeaders().getFirst("Authorization"))) {
                    ex.sendResponseHeaders(401, -1);
                    return;
                }
                byte[] body = "{\"token\":\"harbor-jwt-1\",\"expires_in\":300}".getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(200, body.length);
                ex.getResponseBody().write(body);
            }
        });
        server.createContext("/v2/" + repo + "/manifests/" + digest, ex -> {
            try (ex) {
                String auth = ex.getRequestHeaders().getFirst("Authorization");
                if (!"Bearer harbor-jwt-1".equals(auth)) {
                    ex.getResponseHeaders().set("WWW-Authenticate",
                            "Bearer realm=\"http://127.0.0.1:" + port + "/service/token\",service=\"harbor-registry\",scope=\"repository:" + repo + ":pull\"");
                    ex.sendResponseHeaders(401, -1);
                    return;
                }
                ex.getResponseHeaders().set("Docker-Content-Digest", digest);
                ex.sendResponseHeaders(200, -1);
            }
        });
        server.createContext("/api/v2.0/projects/source2deploy/immutabletagrules", ex -> {
            try (ex) {
                if (!expectedBasic.equals(ex.getRequestHeaders().getFirst("Authorization"))) {
                    ex.sendResponseHeaders(401, -1);
                    return;
                }
                String payload = """
                        [{"id":1,"action":"immutable","disabled":%s,
                          "tag_selectors":[{"kind":"doublestar","decoration":"matches","pattern":"sha-*"}]}]
                        """.formatted(!immutableEnabled.get());
                byte[] body = payload.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(200, body.length);
                ex.getResponseBody().write(body);
            }
        });
        server.createContext("/api/v2.0/projects/source2deploy/repositories/", ex -> {
            try (ex) {
                if (!expectedBasic.equals(ex.getRequestHeaders().getFirst("Authorization"))) {
                    ex.sendResponseHeaders(401, -1);
                    return;
                }
                String rawPath = ex.getRequestURI().getRawPath();
                if (!rawPath.contains(project + "%252Fapi/artifacts/" + digest)) {
                    ex.sendResponseHeaders(404, -1);
                    return;
                }
                byte[] body = ("{\"digest\":\"" + digest + "\"}").getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().set("Content-Type", "application/json");
                ex.sendResponseHeaders(200, body.length);
                ex.getResponseBody().write(body);
            }
        });
        server.start();
        try {
            HttpClient client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                    .followRedirects(HttpClient.Redirect.NEVER).build();
            String basic = RegistryAccess.credentials(endpoint, Files.writeString(dir.resolve(project + ".basic"), robotCred));

            assertTrue(RegistryAccess.matches(client, endpoint, repo, digest, digest, basic));
            assertEquals(1, tokenRequests.get());

            // Wrong password fails closed
            String wrong = RegistryAccess.credentials(endpoint, Files.writeString(dir.resolve("wrong.basic"), "robot$source2deploy+reader:bad"));
            assertFalse(RegistryAccess.matches(client, endpoint, repo, digest, digest, wrong));

            // Harbor immutability rule check & artifact double-encoding check
            assertTrue(HarborPolicy.verifyImmutabilityRule(client, endpoint, "source2deploy", basic));
            immutableEnabled.set(false);
            assertFalse(HarborPolicy.verifyImmutabilityRule(client, endpoint, "source2deploy", basic));
            assertTrue(HarborPolicy.verifyArtifactPresent(client, endpoint, "source2deploy", project + "/api", digest, basic));
        } finally {
            server.stop(0);
        }
    }
}
