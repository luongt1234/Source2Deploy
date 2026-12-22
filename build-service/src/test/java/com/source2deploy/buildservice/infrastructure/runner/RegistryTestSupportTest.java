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
