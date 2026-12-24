package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "release.sandbox.enabled", havingValue = "true")
class VaultSecrets {
    record Ref(UUID project, String environment, String service, String key, UUID version) {
        Ref {
            if (project == null || version == null || !environment.matches("[A-Za-z0-9._-]{1,50}")
                    || environment.equals(".") || environment.equals("..")
                    || !service.matches("[a-z0-9]+(-[a-z0-9]+)*") || !key.matches("[A-Za-z_][A-Za-z0-9_]{0,127}"))
                throw denied();
        }

        String path() {
            return "/v1/secret/data/s2d/" + project + "/" + environment + "/" + service + "/" + key + "/" + version;
        }
    }

    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper json;
    private final URI endpoint;
    private final Path readers;

    VaultSecrets(ObjectMapper json, @Value("${release.sandbox.vault-url:}") String endpoint,
                 @Value("${release.sandbox.vault-readers:}") String readers) {
        this.json = json;
        this.endpoint = URI.create(endpoint);
        this.readers = Path.of(readers);
    }

    byte[] read(Ref ref) {
        try {
            Path token = readers.resolve(ref.project().toString()).resolve(ref.environment()).resolve(ref.service()+".token");
            var response = send(endpoint.resolve(ref.path() + "?version=1"),token,null);
            var data = json.readTree(response).path("data");
            var metadata = data.path("metadata");
            if (metadata.path("version").asInt() != 1 || metadata.path("destroyed").asBoolean(true)
                    || !metadata.path("deletion_time").asText("invalid").isEmpty()
                    || !data.at("/data/value").isTextual()) throw denied();
            var bytes = data.at("/data/value").binaryValue();
            if (bytes == null || bytes.length == 0 || bytes.length > 65536) throw denied();
            return bytes;
        } catch (IOException | IllegalArgumentException invalid) {
            throw denied();
        }
    }

    /** Used by the separate import CLI only. Never overwrite an existing version, even on retry. */
    void copyAndVerify(Ref ref, byte[] value, Path writer) {
        if (value.length == 0 || value.length > 65536) throw denied();
        try {
            var body = json.writeValueAsBytes(Map.of("options",Map.of("cas",0),"data",Map.of("value",value)));
            send(endpoint.resolve(ref.path()),writer,body);
            var actual = read(ref);
            try {
                if (!Arrays.equals(value,actual)) throw denied();
            } finally {
                Arrays.fill(actual,(byte)0);
            }
        } catch (IOException invalid) {
            throw denied();
        }
    }

    private byte[] send(URI uri, Path token, byte[] body) {
        if (endpoint.getHost() == null || endpoint.getUserInfo()!=null || endpoint.getQuery()!=null
                || endpoint.getFragment()!=null || !endpoint.getPath().isEmpty() || !token.isAbsolute()
                || !("https".equals(endpoint.getScheme()) || "http".equals(endpoint.getScheme())
                && Set.of("127.0.0.1","localhost","[::1]").contains(endpoint.getHost()))) throw denied();
        HttpRequest request;
        try {
            var builder = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(8))
                    .header("X-Vault-Token",Files.readString(token).strip());
            request = (body == null ? builder.GET() : builder.header("Content-Type","application/json")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body))).build();
        } catch (IllegalArgumentException | IOException invalid) {
            throw denied();
        }
        try {
            var result = client.send(request,HttpResponse.BodyHandlers.ofByteArray());
            int status = result.statusCode();
            if (status == 429 || status >= 500) throw new SandboxUnavailable();
            // A CAS conflict can be a retry after a lost ACK. Always compare using the reader token.
            if (body != null && status == 400) return null;
            if (status != 200 || result.body().length > 131072) throw denied();
            return result.body();
        } catch (IOException unavailable) {
            throw new SandboxUnavailable();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new SandboxUnavailable();
        }
    }

    static SandboxPolicy.Denied denied() {
        return new SandboxPolicy.Denied("SECRET_DENIED");
    }
}
