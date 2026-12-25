package com.source2deploy.buildservice.infrastructure.runner;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.buildservice.application.port.output.BuildRunner.*;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;

import software.amazon.awssdk.services.ecr.EcrClient;
import software.amazon.awssdk.services.ecr.model.*;

import java.net.*;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

class RegistryTestSupportTest {
    @Test
    void refreshesExpiringEcrToken() {
        var ecr = mock(EcrClient.class);
        var expiring =
                AuthorizationData.builder()
                        .authorizationToken("expired")
                        .expiresAt(Instant.now())
                        .build();
        var fresh =
                expiring.toBuilder()
                        .authorizationToken("fresh")
                        .expiresAt(Instant.now().plusSeconds(4000))
                        .build();
        when(ecr.getAuthorizationToken(any(GetAuthorizationTokenRequest.class)))
                .thenReturn(
                        GetAuthorizationTokenResponse.builder().authorizationData(expiring).build(),
                        GetAuthorizationTokenResponse.builder().authorizationData(fresh).build());
        var token = new RunnerConfiguration.EcrToken(() -> ecr);
        assertEquals("expired", token.get());
        assertEquals("fresh", token.get());
        assertEquals("fresh", token.get());
        verify(ecr, times(2)).getAuthorizationToken(any(GetAuthorizationTokenRequest.class));
    }

    @Test
    void ecrRequiresNamedBuilderAndRegionalEndpoint() {
        var config = new RunnerConfiguration();
        var url = URI.create("https://123456789012.dkr.ecr.us-east-1.amazonaws.com");
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        config.containerRunner(
                                null, null, "ecr", url, "bucket", "", "app", "us-east-1"));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        config.containerRunner(
                                null, null, "ecr", url, "bucket", "isolated", "app", "eu-west-1"));
        assertEquals(
                "ecr",
                config.containerRunner(
                                null, null, "ecr", url, "bucket", "isolated", "app", "us-east-1")
                        .mode());
    }

    @Test
    void verifiesDigestAfterCommitAndRecoversWhenResponseIsLost() throws Exception {
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var remote = new AtomicReference<String>();
        var puts = new java.util.concurrent.atomic.AtomicInteger();
        var expected = "sha256:" + "a".repeat(64);
        server.createContext("/", exchange -> {
            try (exchange) {
                if (exchange.getRequestMethod().equals("PUT")) {
                    exchange.getRequestBody().readAllBytes();
                    int attempt = puts.incrementAndGet();
                    remote.set(attempt == 1 ? "sha256:" + "b".repeat(64) : expected);
                    exchange.sendResponseHeaders(attempt == 1 ? 201 : 503, -1);
                } else if (remote.get() == null) {
                    exchange.sendResponseHeaders(404, -1);
                } else {
                    exchange.getResponseHeaders().set("Docker-Content-Digest", remote.get());
                    exchange.sendResponseHeaders(200, -1);
                }
            }
        });
        server.start();
        try {
            var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var registry = new OciRegistry(new ObjectMapper(), uri, null);
            var ctx = mock(Context.class);
            when(ctx.active()).thenReturn(true);
            when(ctx.intent()).thenReturn(new Intent(uri.getAuthority() + "/app", expected, new byte[]{1}, 1));
            assertEquals("IMAGE_VERIFY_FAILED", assertThrows(Failure.class,
                    () -> registry.publish(null, "app", "tag", ctx, "")).getMessage());
            assertEquals("IMAGE_TAG_CONFLICT", assertThrows(Failure.class,
                    () -> registry.publish(null, "app", "tag", ctx, "")).getMessage());
            remote.set(null);
            assertThrows(Failure.class, () -> registry.publish(null, "app", "tag", ctx, ""));
            assertEquals(expected, registry.publish(null, "app", "tag", ctx, "").digest());
            assertEquals(2, puts.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void recoversOnlyMatchingManifestAndSendsAuth() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String digest = "sha256:" + "b".repeat(64);
        var authorization = new AtomicReference<String>();
        server.createContext(
                "/",
                exchange -> {
                    authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                    exchange.getResponseHeaders().set("Docker-Content-Digest", digest);
                    exchange.sendResponseHeaders(200, -1);
                    exchange.close();
                });
        server.start();
        try {
            var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
            var registry = new OciRegistry(new ObjectMapper(), uri, () -> "test");
            var context = mock(Context.class);
            when(context.active()).thenReturn(true);
            assertThrows(Failure.class, () -> registry.publish(null, "app", "tag", context, ""));
            when(context.intent())
                    .thenReturn(new Intent(uri.getAuthority() + "/app", digest, new byte[] {1}, 1));
            assertEquals(digest, registry.publish(null, "app", "tag", context, "").digest());
            assertEquals("Basic test", authorization.get());
        } finally {
            server.stop(0);
        }
    }
}
