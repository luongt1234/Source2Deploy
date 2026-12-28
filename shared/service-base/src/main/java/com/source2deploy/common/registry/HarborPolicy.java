package com.source2deploy.common.registry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Harbor REST API v2.0 policy helpers for rollback protection (tag immutability and artifact verification).
 */
public final class HarborPolicy {
    private static final ObjectMapper JSON = new ObjectMapper();

    private HarborPolicy() {}

    /**
     * Verifies that the target Harbor project has at least one enabled tag immutability rule protecting
     * pushed release tags from overwrite or deletion during the rollback window.
     */
    public static boolean verifyImmutabilityRule(HttpClient client, URI endpoint, String harborProject,
                                                 String basicToken) throws IOException, InterruptedException {
        RegistryAccess.requireSecureEndpoint(endpoint);
        if (harborProject == null || !harborProject.matches("[a-z0-9][a-z0-9._-]{0,80}")) {
            throw new IOException("Invalid Harbor project name");
        }
        URI uri = endpoint.resolve("/api/v2.0/projects/" + harborProject + "/immutabletagrules");
        var request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(8))
                .GET()
                .header("Accept", "application/json")
                .header("Authorization", "Basic " + basicToken)
                .build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString(UTF_8));
        if (response.statusCode() >= 500 || response.statusCode() == 429) {
            throw new IOException("Harbor API unavailable: " + response.statusCode());
        }
        if (response.statusCode() != 200) return false;
        JsonNode rules = JSON.readTree(response.body());
        if (!rules.isArray()) return false;
        for (JsonNode rule : rules) {
            if (rule.path("disabled").asBoolean(false)) continue;
            if (!"immutable".equalsIgnoreCase(rule.path("action").asText())) continue;
            if (protectsReleaseTags(rule)) return true;
        }
        return false;
    }

    /**
     * Verifies an artifact digest via Harbor REST API v2.0 (double-URL-encoding nested repository paths).
     */
    public static boolean verifyArtifactPresent(HttpClient client, URI endpoint, String harborProject,
                                                String repositorySubpath, String digest, String basicToken)
            throws IOException, InterruptedException {
        RegistryAccess.requireSecureEndpoint(endpoint);
        if (harborProject == null || repositorySubpath == null || digest == null
                || !digest.matches("sha256:[a-f0-9]{64}")) {
            return false;
        }
        String doubleEncoded = URLEncoder.encode(URLEncoder.encode(repositorySubpath, UTF_8), UTF_8);
        URI uri = endpoint.resolve("/api/v2.0/projects/" + harborProject + "/repositories/"
                + doubleEncoded + "/artifacts/" + digest);
        var request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(8))
                .GET()
                .header("Accept", "application/json")
                .header("Authorization", "Basic " + basicToken)
                .build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString(UTF_8));
        if (response.statusCode() >= 500 || response.statusCode() == 429) {
            throw new IOException("Harbor API unavailable: " + response.statusCode());
        }
        if (response.statusCode() != 200) return false;
        return digest.equals(JSON.readTree(response.body()).path("digest").asText(null));
    }

    private static boolean protectsReleaseTags(JsonNode rule) {
        JsonNode tagSelectors = rule.path("tag_selectors");
        if (!tagSelectors.isArray() || tagSelectors.isEmpty()) return false;
        for (JsonNode sel : tagSelectors) {
            if (!"doublestar".equals(sel.path("kind").asText())) continue;
            if (!"matches".equals(sel.path("decoration").asText())) continue;
            String pattern = sel.path("pattern").asText("");
            if ("**".equals(pattern) || "*".equals(pattern) || "sha-*".equals(pattern) || "sha-**".equals(pattern)) {
                return true;
            }
        }
        return false;
    }
}
