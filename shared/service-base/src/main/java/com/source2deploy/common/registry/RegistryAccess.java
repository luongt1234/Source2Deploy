package com.source2deploy.common.registry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Registry authentication and OCI digest verification helpers.
 * Supports per-project Basic auth (Zot) and same-origin OCI Bearer token exchange (Harbor).
 */
public final class RegistryAccess {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern BEARER_PARAM = Pattern.compile("([a-zA-Z0-9_-]+)=\"([^\"]*)\"");
    private static final String ACCEPT_MANIFEST =
            "application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json";

    private RegistryAccess() {}

    public record BearerToken(String token, Instant expiresAt) {
        public boolean isExpired(Instant now) {
            return expiresAt == null || !now.plusSeconds(30).isBefore(expiresAt);
        }
    }

    public static String credentials(URI endpoint, Path file) throws IOException {
        requireSecureEndpoint(endpoint);
        String value = Files.readString(file).stripTrailing();
        // Allow Harbor robot accounts such as robot$source2deploy+builder:<secret>
        if (!value.matches("[a-zA-Z0-9_.+$@-]+:[^\\r\\n]+")) throw new IOException("Invalid credentials");
        return Base64.getEncoder().encodeToString(value.getBytes(UTF_8));
    }

    public static void requireSecureEndpoint(URI endpoint) throws IOException {
        if (endpoint == null || endpoint.getHost() == null || endpoint.getUserInfo() != null
                || endpoint.getFragment() != null)
            throw new IOException("Invalid registry endpoint");
        if (!"https".equals(endpoint.getScheme()) && !("http".equals(endpoint.getScheme())
                && Set.of("localhost", "127.0.0.1", "[::1]").contains(endpoint.getHost())))
            throw new IOException("Registry requires TLS outside loopback");
    }

    public static URI parseBearerChallenge(URI endpoint, String wwwAuthenticate) throws IOException {
        requireSecureEndpoint(endpoint);
        if (wwwAuthenticate == null || !wwwAuthenticate.regionMatches(true, 0, "Bearer ", 0, 7))
            throw new IOException("Unsupported authentication challenge");
        Map<String, String> params = new LinkedHashMap<>();
        Matcher matcher = BEARER_PARAM.matcher(wwwAuthenticate.substring(7));
        while (matcher.find()) {
            params.put(matcher.group(1).toLowerCase(), matcher.group(2));
        }
        String realmRaw = params.get("realm");
        if (realmRaw == null || realmRaw.isBlank()) throw new IOException("Missing Bearer realm");
        URI realm;
        try {
            realm = URI.create(realmRaw);
        } catch (IllegalArgumentException ex) {
            throw new IOException("Invalid Bearer realm", ex);
        }
        requireSecureEndpoint(realm);
        if (!sameOrigin(endpoint, realm)) {
            throw new IOException("Refusing to send credentials to cross-origin token realm");
        }
        StringBuilder query = new StringBuilder();
        if (realm.getRawQuery() != null && !realm.getRawQuery().isBlank()) {
            query.append(realm.getRawQuery());
        }
        appendQuery(query, "service", params.get("service"));
        appendQuery(query, "scope", params.get("scope"));
        String base = realm.getScheme() + "://" + realm.getAuthority() + (realm.getRawPath() == null ? "" : realm.getRawPath());
        return URI.create(query.isEmpty() ? base : base + "?" + query);
    }

    public static BearerToken exchangeBearerToken(HttpClient client, URI endpoint, String wwwAuthenticate,
                                                  String basicToken) throws IOException, InterruptedException {
        URI tokenUri = parseBearerChallenge(endpoint, wwwAuthenticate);
        var builder = HttpRequest.newBuilder(tokenUri)
                .timeout(Duration.ofSeconds(5))
                .GET()
                .header("Accept", "application/json");
        if (basicToken != null && !basicToken.isBlank()) {
            builder.header("Authorization", "Basic " + basicToken);
        }
        var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(UTF_8));
        if (response.statusCode() >= 500 || response.statusCode() == 429) {
            throw new IOException("Token service unavailable: " + response.statusCode());
        }
        if (response.statusCode() != 200) {
            throw new IOException("Token exchange rejected: " + response.statusCode());
        }
        JsonNode body = JSON.readTree(response.body());
        String token = body.path("token").asText("");
        if (token.isBlank()) token = body.path("access_token").asText("");
        if (token.isBlank() || token.chars().anyMatch(Character::isISOControl)) {
            throw new IOException("Empty or invalid Bearer token");
        }
        long expiresIn = body.path("expires_in").asLong(60L);
        long clamped = Math.max(5L, Math.min(86400L, expiresIn));
        return new BearerToken(token, Instant.now().plusSeconds(clamped));
    }

    public static boolean matches(HttpClient client, URI endpoint, String repository, String ref, String digest,
                                  String token) throws IOException, InterruptedException {
        return matches(client, endpoint, repository, ref, digest, token, Duration.ofSeconds(8));
    }

    public static boolean matches(HttpClient client, URI endpoint, String repository, String ref, String digest,
                                  String token, Duration timeout) throws IOException, InterruptedException {
        URI manifestUri = endpoint.resolve("/v2/" + repository + "/manifests/" + ref);
        var request = HttpRequest.newBuilder(manifestUri)
                .timeout(timeout)
                .method("HEAD", HttpRequest.BodyPublishers.noBody())
                .header("Accept", ACCEPT_MANIFEST)
                .header("Authorization", "Basic " + token)
                .build();
        var result = client.send(request, HttpResponse.BodyHandlers.discarding());
        if (result.statusCode() == 401) {
            var challenge = result.headers().firstValue("WWW-Authenticate").orElse(null);
            if (challenge != null && challenge.regionMatches(true, 0, "Bearer ", 0, 7)) {
                BearerToken bearer;
                try {
                    bearer = exchangeBearerToken(client, endpoint, challenge, token);
                } catch (IOException rejected) {
                    if (rejected.getMessage() != null && rejected.getMessage().startsWith("Token service unavailable")) {
                        throw rejected;
                    }
                    return false;
                }
                var retry = HttpRequest.newBuilder(manifestUri)
                        .timeout(timeout)
                        .method("HEAD", HttpRequest.BodyPublishers.noBody())
                        .header("Accept", ACCEPT_MANIFEST)
                        .header("Authorization", "Bearer " + bearer.token())
                        .build();
                result = client.send(retry, HttpResponse.BodyHandlers.discarding());
            }
        }
        if (result.statusCode() >= 500 || result.statusCode() == 429) throw new IOException("Registry unavailable");
        return result.statusCode() == 200 && digest.equals(result.headers().firstValue("Docker-Content-Digest").orElse(null));
    }

    private static boolean sameOrigin(URI a, URI b) {
        return a.getScheme().equalsIgnoreCase(b.getScheme())
                && a.getHost().equalsIgnoreCase(b.getHost())
                && effectivePort(a) == effectivePort(b);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() > 0) return uri.getPort();
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }

    private static void appendQuery(StringBuilder query, String name, String value) {
        if (value == null || value.isBlank()) return;
        if (!query.isEmpty()) query.append('&');
        query.append(URLEncoder.encode(name, UTF_8)).append('=').append(URLEncoder.encode(value, UTF_8));
    }
}
