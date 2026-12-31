package com.source2deploy.gateway;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import com.source2deploy.security.GatewayHop;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("dev")
class GatewayServiceApplicationTests {
    private static final String TEST_GATEWAY_KEY = "a".repeat(64);
    private static final String ISSUER = "https://issuer.example.test";
    private static final RSAKey SIGNING_KEY = signingKey();
    private static final HttpServer upstream = startUpstream();

    @LocalServerPort int port;

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry config) throws IOException {
        Path keys = Files.createTempDirectory("s2d-gateway-test-keys");
        Path accountKey = Files.createDirectory(keys.resolve("auth-user-api"));
        Files.writeString(accountKey.resolve("key"), TEST_GATEWAY_KEY);
        Files.writeString(Files.createDirectory(keys.resolve("build-service")).resolve("key"), "b".repeat(64));
        Files.writeString(Files.createDirectory(keys.resolve("source-service")).resolve("key"), "c".repeat(64));
        Files.writeString(Files.createDirectory(keys.resolve("deployment-service")).resolve("key"), "d".repeat(64));
        Files.writeString(Files.createDirectory(keys.resolve("project-service")).resolve("key"), "e".repeat(64));
        config.add("PROJECT_SERVICE_URL", () -> "http://127.0.0.1:" + upstream.getAddress().getPort());
        config.add("DEPLOYMENT_SERVICE_URL", () -> "http://127.0.0.1:" + upstream.getAddress().getPort());
        config.add("BUILD_SERVICE_URL", () -> "http://127.0.0.1:" + upstream.getAddress().getPort());
        config.add("SOURCE_SERVICE_URL", () -> "http://127.0.0.1:" + upstream.getAddress().getPort());
        config.add("security.gateway.key-directory", keys::toString);
        config.add("AUTH_SERVICE_URL", () -> "http://127.0.0.1:" + upstream.getAddress().getPort());
        config.add("AUTH_ISSUER", () -> ISSUER);
        config.add("AUTH_JWKS_URI", () -> "http://127.0.0.1:" + upstream.getAddress().getPort() + "/jwks");
    }

    @AfterAll
    static void stopUpstream() {
        upstream.stop(0);
    }

    @Test
    void enforcesRoutePermissionAndReplacesUntrustedHeaders() throws JOSEException {
        var http = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build();
        var roles = List.of("USER");
        var permissions = List.of("identity:read");
        var claims = claims("identity:read", roles, permissions);
        http.get().uri("/api/v1/users/me").exchange().expectStatus().isUnauthorized();
        for (String token : List.of(sign(claims, signingKey()),
                sign(new JWTClaimsSet.Builder(claims).issuer("https://other.example.test").build(), SIGNING_KEY),
                sign(new JWTClaimsSet.Builder(claims).audience("web-client").build(), SIGNING_KEY),
                sign(new JWTClaimsSet.Builder(claims).expirationTime(Date.from(Instant.now().minusSeconds(120))).build(), SIGNING_KEY),
                sign(new JWTClaimsSet.Builder(claims).claim("token_use", "id").build(), SIGNING_KEY),
                sign(new JWTClaimsSet.Builder(claims).claim("cnf", java.util.Map.of("jkt", "bound")).build(), SIGNING_KEY))) {
            http.get().uri("/api/v1/users/me").headers(headers -> headers.setBearerAuth(token))
                    .exchange().expectStatus().isUnauthorized();
        }
        for (String token : List.of(sign(claims("openid", roles, permissions), SIGNING_KEY),
                sign(claims("identity:read", List.of(), permissions), SIGNING_KEY),
                sign(claims("identity:read", roles, List.of()), SIGNING_KEY))) {
            http.get().uri("/api/v1/users/me").headers(headers -> headers.setBearerAuth(token))
                    .exchange().expectStatus().isForbidden();
        }

        String allowed = sign(claims, SIGNING_KEY);
        http.get().uri("/api/v1/users/me").headers(headers -> {
            headers.setBearerAuth(allowed);
            headers.set(HttpHeaders.COOKIE, "S2DSESSION=browser-test-session");
            headers.set(GatewayHop.KEY_HEADER, "untrusted");
            headers.set(GatewayHop.SUBJECT_HEADER, "untrusted-user");
            headers.setOrigin("http://localhost:5173");
            headers.set("X-Correlation-ID", "gateway-integration");
        }).exchange().expectStatus().isOk()
                .expectHeader().doesNotExist(HttpHeaders.SET_COOKIE)
                .expectHeader().valueEquals("X-Correlation-ID", "gateway-integration")
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "http://localhost:5173")
                .expectBody(String.class).isEqualTo("null|null|gateway-integration|null|" + TEST_GATEWAY_KEY + "|local-test-user");
    }

    @Test
    void registryLookupUsesBuildServiceRouteAndGatewayKey() throws JOSEException {
        String token = sign(claims("deployment:read", List.of("USER"), List.of("deployment:read")), SIGNING_KEY);
        WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build()
                .get().uri("/api/v1/registry/images/42").headers(headers -> headers.setBearerAuth(token))
                .exchange().expectStatus().isOk().expectBody(String.class).isEqualTo("b".repeat(64));
    }

    @Test
    void sourceRoutesForwardSubjectAndAllowGitHubWebhookWithoutJwt() throws JOSEException {
        var http = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build();
        String token = sign(claims("source:read", List.of("USER"), List.of("source:read")), SIGNING_KEY);

        http.get().uri("/api/v1/sources/project/123")
                .headers(headers -> headers.setBearerAuth(token))
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).isEqualTo("c".repeat(64) + "|local-test-user");

        http.post().uri("/api/v1/sources/webhooks/github")
                .header(GatewayHop.SUBJECT_HEADER, "spoofed")
                .bodyValue("{\"ref\":\"refs/heads/main\"}")
                .exchange()
                .expectStatus().isOk()
                .expectBody(String.class).isEqualTo("c".repeat(64) + "|null");
    }

    @Test
    void releaseRoutesRequireMatchingPermissionAndForwardVerifiedSubject() throws JOSEException {
        var http = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build();
        String root = "/api/v1/release-groups";
        for (String suffix : List.of("", "/42", "/42/runtime", "/42/approve", "/42/services/api/retry", "/42/cancel", "/42/rollout/retry-rollback")) {
            boolean read = suffix.equals("/42") || suffix.equals("/42/runtime");
            String permission = read ? "deployment:read"
                    : suffix.endsWith("cancel") || suffix.endsWith("retry-rollback") ? "deployment:cancel" : "deployment:create";
            String token = sign(claims(permission, List.of("USER"), List.of(permission)), SIGNING_KEY);
            var method = read ? org.springframework.http.HttpMethod.GET : org.springframework.http.HttpMethod.POST;
            http.method(method).uri(root + suffix).headers(headers -> headers.setBearerAuth(token))
                    .header(GatewayHop.SUBJECT_HEADER, "spoofed").header("Idempotency-Key", "cmd")
                    .exchange().expectStatus().isOk().expectBody(String.class)
                    .isEqualTo("d".repeat(64) + "|local-test-user|cmd");
        }
        String viewer = sign(claims("deployment:read", List.of("USER"), List.of("deployment:read")), SIGNING_KEY);
        http.post().uri(root + "/42/approve").headers(h -> h.setBearerAuth(viewer))
                .exchange().expectStatus().isForbidden();
    }

    @Test
    void projectRoutesStripSpoofedRoleHeadersAndForwardVerifiedJwtRoles() throws JOSEException {
        var http = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port).build();
        String userToken = sign(claims("project:read project:create", List.of("USER"), List.of("project:read", "project:create")), SIGNING_KEY);
        String adminToken = sign(claims("project:read project:create", List.of("ADMIN"), List.of("project:read", "project:create")), SIGNING_KEY);

        // Regular USER trying to spoof X-S2D-User-Roles=ADMIN and X-User-Id=victim gets stripped and replaced with JWT claims
        http.get().uri("/api/v1/projects")
                .headers(h -> {
                    h.setBearerAuth(userToken);
                    h.set(GatewayHop.ROLES_HEADER, "ADMIN");
                    h.set(GatewayHop.PERMISSIONS_HEADER, "deployment:create");
                    h.set(GatewayHop.LEGACY_USER_HEADER, "victim");
                })
                .exchange().expectStatus().isOk()
                .expectBody(String.class)
                .isEqualTo("e".repeat(64) + "|local-test-user|USER|project:read,project:create|null");

        // Real ADMIN receives verified ADMIN role header, and new project write routes (PATCH/archive/resync/delete repo) pass Gateway rules
        http.patch().uri("/api/v1/projects/42")
                .headers(h -> h.setBearerAuth(adminToken))
                .exchange().expectStatus().isOk()
                .expectBody(String.class)
                .isEqualTo("e".repeat(64) + "|local-test-user|ADMIN|project:read,project:create|null");

        http.post().uri("/api/v1/projects/42/archive").headers(h -> h.setBearerAuth(adminToken))
                .exchange().expectStatus().isOk();
        http.post().uri("/api/v1/projects/42/grants/resync").headers(h -> h.setBearerAuth(adminToken))
                .exchange().expectStatus().isOk();
        http.delete().uri("/api/v1/projects/42/repositories/worker").headers(h -> h.setBearerAuth(adminToken))
                .exchange().expectStatus().isOk();

        // Read-only user is forbidden from PATCH/archive/resync/delete
        String readOnly = sign(claims("project:read", List.of("USER"), List.of("project:read")), SIGNING_KEY);
        http.patch().uri("/api/v1/projects/42").headers(h -> h.setBearerAuth(readOnly))
                .exchange().expectStatus().isForbidden();
        http.post().uri("/api/v1/projects/42/grants/resync").headers(h -> h.setBearerAuth(readOnly))
                .exchange().expectStatus().isForbidden();
    }

    private JWTClaimsSet claims(String scope, List<String> roles, List<String> permissions) {
        return new JWTClaimsSet.Builder().issuer(ISSUER).audience("source2deploy-api").subject("local-test-user")
                .expirationTime(Date.from(Instant.now().plusSeconds(300))).claim("token_use", "access")
                .claim("scope", scope).claim("roles", roles)
                .claim("permissions", permissions).build();
    }

    private static RSAKey signingKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("test").generate();
        } catch (JOSEException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private String sign(JWTClaimsSet claims, RSAKey key) throws JOSEException {
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private static HttpServer startUpstream() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/jwks", exchange -> {
                try (exchange) {
                    byte[] body = new JWKSet(SIGNING_KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.createContext("/api/v1/users/me", exchange -> {
                try (exchange) {
                    var headers = exchange.getRequestHeaders();
                    byte[] body = String.join("|", headers.getFirst(HttpHeaders.AUTHORIZATION),
                            headers.getFirst(HttpHeaders.COOKIE),
                            headers.getFirst("X-Correlation-ID"), headers.getFirst(HttpHeaders.ORIGIN),
                            headers.getFirst(GatewayHop.KEY_HEADER), headers.getFirst(GatewayHop.SUBJECT_HEADER))
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Set-Cookie", "upstream=test; HttpOnly");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.createContext("/api/v1/projects", exchange -> {
                try (exchange) {
                    var h = exchange.getRequestHeaders();
                    byte[] body = String.join("|",
                            String.valueOf(h.getFirst(GatewayHop.KEY_HEADER)),
                            String.valueOf(h.getFirst(GatewayHop.SUBJECT_HEADER)),
                            String.valueOf(h.getFirst(GatewayHop.ROLES_HEADER)),
                            String.valueOf(h.getFirst(GatewayHop.PERMISSIONS_HEADER)),
                            String.valueOf(h.getFirst(GatewayHop.LEGACY_USER_HEADER)))
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.createContext("/api/v1/release-groups", exchange -> {
                try (exchange) {
                    var h = exchange.getRequestHeaders();
                    byte[] body = (h.getFirst(GatewayHop.KEY_HEADER) + "|" + h.getFirst(GatewayHop.SUBJECT_HEADER)
                            + "|" + h.getFirst("Idempotency-Key")).getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.createContext("/api/v1/registry/images/42", exchange -> {
                try (exchange) {
                    String key = exchange.getRequestHeaders().getFirst(GatewayHop.KEY_HEADER);
                    byte[] body = String.valueOf(key).getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.createContext("/api/v1/sources/project/123", exchange -> {
                try (exchange) {
                    var h = exchange.getRequestHeaders();
                    byte[] body = (h.getFirst(GatewayHop.KEY_HEADER) + "|" + h.getFirst(GatewayHop.SUBJECT_HEADER))
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.createContext("/api/v1/sources/webhooks/github", exchange -> {
                try (exchange) {
                    var h = exchange.getRequestHeaders();
                    byte[] body = (h.getFirst(GatewayHop.KEY_HEADER) + "|" + h.getFirst(GatewayHop.SUBJECT_HEADER))
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new IllegalStateException("Could not start the test upstream", ex);
        }
    }
}
