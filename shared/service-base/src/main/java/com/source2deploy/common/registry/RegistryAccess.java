package com.source2deploy.common.registry;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Credentials are supplied per project, separately for the writer and the reader. */
public final class RegistryAccess {
    private RegistryAccess() {}

    public static String credentials(URI endpoint, Path file) throws IOException {
        if (!"https".equals(endpoint.getScheme()) && !("http".equals(endpoint.getScheme())
                && Set.of("localhost", "127.0.0.1", "[::1]").contains(endpoint.getHost())))
            throw new IOException("Registry requires TLS outside loopback");
        String value = Files.readString(file).stripTrailing();
        if (!value.matches("[a-zA-Z0-9_.-]+:[^\\r\\n]+")) throw new IOException("Invalid credentials");
        return Base64.getEncoder().encodeToString(value.getBytes(UTF_8));
    }

    public static boolean matches(HttpClient client, URI endpoint, String repository, String ref, String digest,
                                  String token) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(endpoint.resolve("/v2/" + repository + "/manifests/" + ref))
                .timeout(Duration.ofSeconds(8)).method("HEAD",HttpRequest.BodyPublishers.noBody())
                .header("Accept", "application/vnd.oci.image.manifest.v1+json")
                .header("Authorization", "Basic " + token).build();
        var result = client.send(request, HttpResponse.BodyHandlers.discarding());
        if (result.statusCode() >= 500 || result.statusCode() == 429) throw new IOException("Registry unavailable");
        return result.statusCode() == 200 && digest.equals(result.headers().firstValue("Docker-Content-Digest").orElse(null));
    }
}
