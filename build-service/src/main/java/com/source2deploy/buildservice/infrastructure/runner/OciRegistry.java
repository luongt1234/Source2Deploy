package com.source2deploy.buildservice.infrastructure.runner;

import static java.net.http.HttpRequest.BodyPublishers;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.common.registry.HarborPolicy;
import com.source2deploy.common.registry.RegistryAccess;
import com.source2deploy.event.build.BuildRequestedEvent;
import com.source2deploy.buildservice.application.port.output.BuildRunner.*;

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.function.Supplier;

final class OciRegistry {
    private static final String MIME = "application/vnd.oci.image.manifest.v1+json";
    private final HttpClient client =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(8))
                    .version(HttpClient.Version.HTTP_1_1)
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
    private final ObjectMapper mapper;
    private final URI endpoint;
    private final Supplier<String> token;
    private volatile RegistryAccess.BearerToken bearer;

    String authority() {
        return endpoint.getAuthority();
    }

    OciRegistry(ObjectMapper mapper, URI endpoint, Supplier<String> token) {
        this.mapper = mapper;
        this.endpoint = endpoint;
        this.token = token;
    }

    OciRegistry authenticated(SignedPublisher publisher, BuildRequestedEvent request) {
        String basic = publisher.credentials(endpoint, request.projectId());
        return new OciRegistry(mapper, endpoint, () -> basic);
    }

    OciRegistry withCredentials(String basic) {
        return new OciRegistry(mapper, endpoint, () -> basic);
    }

    void verifyHarborRetention(String harborProject, String basic) throws IOException, InterruptedException {
        boolean ok = HarborPolicy.verifyImmutabilityRule(client, endpoint, harborProject, basic);
        if (!ok) throw new Failure("HARBOR_RETENTION_UNVERIFIED", false);
    }

    private HttpResponse<Void> send(
            URI uri, String method, HttpRequest.BodyPublisher body, String type)
            throws IOException, InterruptedException {
        if (!endpoint.getScheme().equals(uri.getScheme())
                || !endpoint.getAuthority().equals(uri.getAuthority())) {
            throw new Failure("REGISTRY_LOCATION_INVALID", false);
        }
        String authHeader = null;
        var cached = this.bearer;
        if (cached != null && !cached.isExpired(Instant.now())) {
            authHeader = "Bearer " + cached.token();
        } else if (token != null) {
            authHeader = "Basic " + token.get();
        }
        var response = execute(uri, method, body, type, authHeader);
        if (response.statusCode() == 401 && token != null) {
            var challenge = response.headers().firstValue("WWW-Authenticate").orElse(null);
            if (challenge != null && challenge.regionMatches(true, 0, "Bearer ", 0, 7)) {
                try {
                    var fresh = RegistryAccess.exchangeBearerToken(client, endpoint, challenge, token.get());
                    this.bearer = fresh;
                    response = execute(uri, method, body, type, "Bearer " + fresh.token());
                } catch (IOException ex) {
                    if (ex.getMessage() != null && ex.getMessage().startsWith("Token service unavailable")) {
                        throw new Failure("REGISTRY_UNAVAILABLE", true);
                    }
                    throw new Failure("REGISTRY_ACCESS_DENIED", false);
                }
            }
        }
        int code = response.statusCode();
        if (code >= 500 || code == 429) throw new Failure("REGISTRY_UNAVAILABLE", true);
        if (code == 401 || code == 403) throw new Failure("REGISTRY_ACCESS_DENIED", false);
        return response;
    }

    private HttpResponse<Void> execute(
            URI uri, String method, HttpRequest.BodyPublisher body, String type, String authHeader)
            throws IOException, InterruptedException {
        var request =
                HttpRequest.newBuilder(uri)
                        .timeout(Duration.ofMinutes(3))
                        .method(method, body)
                        .header("Accept", MIME);
        if (type != null) request.header("Content-Type", type);
        if (authHeader != null) request.header("Authorization", authHeader);
        return client.send(request.build(), HttpResponse.BodyHandlers.discarding());
    }

    private String remoteDigest(URI uri) throws IOException, InterruptedException {
        var response = send(uri, "HEAD", BodyPublishers.noBody(), null);
        if (response.statusCode() == 404) return null;
        if (response.statusCode() != 200) throw new Failure("REGISTRY_LOOKUP_FAILED", true);
        return response.headers()
                .firstValue("Docker-Content-Digest")
                .orElseThrow(() -> new Failure("REGISTRY_DIGEST_MISSING", false));
    }

    private void blob(URI base, String digest, Path file) throws IOException, InterruptedException {
        URI target = base.resolve("blobs/" + digest);
        if (digest.equals(remoteDigest(target))) return;
        URI uploads = base.resolve("blobs/uploads/");
        var start = send(uploads, "POST", BodyPublishers.noBody(), null);
        if (start.statusCode() != 202) throw new Failure("REGISTRY_UPLOAD_REJECTED", false);
        URI location = uploads.resolve(start.headers().firstValue("Location").orElseThrow());
        URI put =
                URI.create(
                        location + (location.getQuery() == null ? "?" : "&") + "digest=" + digest);
        if (send(put, "PUT", BodyPublishers.ofFile(file), "application/octet-stream").statusCode()
                != 201) {
            throw new Failure("REGISTRY_UPLOAD_FAILED", true);
        }
    }

    private static Path blobPath(Path root, JsonNode ref) {
        String digest = ref.path("digest").asText();
        if (!digest.matches("sha256:[0-9a-f]{64}")) throw new Failure("INVALID_OCI_DIGEST", false);
        return root.resolve("blobs/sha256/" + digest.substring(7));
    }

    private JsonNode unpack(Path tarFile, Path root) throws IOException {
        Files.createDirectories(root.resolve("blobs/sha256"));
        try (var tar = new TarArchiveInputStream(Files.newInputStream(tarFile))) {
            long total = 0;
            for (var item = tar.getNextEntry(); item != null; item = tar.getNextEntry()) {
                String name = item.getName();
                if (!name.equals("index.json") && !name.matches("blobs/sha256/[a-f0-9]{64}"))
                    continue;
                if (!item.isFile() || (total += item.getSize()) > 4L * 1024 * 1024 * 1024) {
                    throw new Failure("OCI_SIZE_EXCEEDED", false);
                }
                Files.copy(tar, root.resolve(name));
            }
        }
        JsonNode refs = mapper.readTree(root.resolve("index.json").toFile()).path("manifests");
        if (refs.size() != 1 || !MIME.equals(refs.get(0).path("mediaType").asText())) {
            throw new Failure("OCI_MANIFEST_UNSUPPORTED", false);
        }
        return refs.get(0);
    }

    Image publish(Path tar, String name, String tag, Context context, String logs)
            throws IOException, InterruptedException {
        return publish(tar, name, tag, context, logs, null, null);
    }

    Image publish(Path tar, String name, String tag, Context context, String logs,
                  SignedPublisher signer, BuildRequestedEvent job) throws IOException, InterruptedException {
        String repository = endpoint.getAuthority() + "/" + name;
        URI base = endpoint.resolve("/v2/" + name + "/");
        URI target = base.resolve("manifests/" + tag);
        if (!context.active()) throw new Failure("BUILD_INTERRUPTED", false);
        String existing = remoteDigest(target);
        if (existing != null) {
            if (context.intent() != null
                    && repository.equals(context.intent().repository())
                    && existing.equals(context.intent().digest())) {
                return new Image(
                        repository,
                        tag,
                        existing,
                        context.intent().size(),
                        "Recovered verified image");
            }
            throw new Failure("IMAGE_TAG_CONFLICT", false);
        }
        if (context.intent() != null) {
            if (!repository.equals(context.intent().repository()))
                throw new Failure("IMAGE_TAG_CONFLICT", false);
            return commit(base, tag, context.intent().digest(), context, logs);
        }
        Path root = tar.resolveSibling("oci");
        var ref = unpack(tar, root);
        Path manifest = blobPath(root, ref);
        if (Files.size(manifest) > 4194304) throw new Failure("OCI_MANIFEST_INVALID", false);
        byte[] data = Files.readAllBytes(manifest);
        String digest = "sha256:" + HexFormat.of().formatHex(SnapshotReader.sha256().digest(data));
        if (!digest.equals(ref.path("digest").asText()))
            throw new Failure("OCI_MANIFEST_INVALID", false);
        var json = mapper.readTree(data);
        var config = json.path("config");
        if (signer != null) {
            verifyBlob(root, config);
            for (var layer : json.path("layers")) verifyBlob(root, layer);
            Files.writeString(root.resolve("oci-layout"), "{\"imageLayoutVersion\":\"1.0.0\"}");
            signer.attest(job, root, repository + "@" + digest, context);
        }
        blob(base, config.path("digest").asText(), blobPath(root, config));
        long size = Files.size(manifest) + config.path("size").asLong();
        for (var layer : json.path("layers")) {
            if (!context.active()) throw new Failure("BUILD_INTERRUPTED", false);
            blob(base, layer.path("digest").asText(), blobPath(root, layer));
            size += layer.path("size").asLong();
        }
        // Persist the exact manifest before the only externally visible tag write.
        context.beforePush(new Intent(repository, digest, data, size));
        return commit(base, tag, digest, context, logs);
    }

    private void verifyBlob(Path root, JsonNode ref) throws IOException {
        var hash = SnapshotReader.sha256();
        try (var stream = new java.security.DigestInputStream(Files.newInputStream(blobPath(root, ref)), hash)) {
            if (stream.transferTo(OutputStream.nullOutputStream()) != ref.path("size").asLong(-1)
                    || !("sha256:" + HexFormat.of().formatHex(hash.digest())).equals(ref.path("digest").asText()))
                throw new Failure("OCI_MANIFEST_INVALID", false);
        }
    }

    private Image commit(URI base, String tag, String digest, Context context, String logs)
            throws IOException, InterruptedException {
        var intent = context.intent();
        if (!context.active()) throw new Failure("BUILD_INTERRUPTED", false);
        URI uri = base.resolve("manifests/" + tag);
        // Recheck after uploading layers. Never overwrite a tag observed with a different digest.
        String existing = remoteDigest(uri);
        if (existing != null) {
            if (!digest.equals(existing)) throw new Failure("IMAGE_TAG_CONFLICT", false);
            return new Image(intent.repository(), tag, digest, intent.size(), "Recovered verified image");
        }
        if (!context.active()) throw new Failure("BUILD_INTERRUPTED", false);
        var result = send(uri, "PUT", BodyPublishers.ofByteArray(intent.manifest()), MIME);
        if (!digest.equals(remoteDigest(uri)))
            throw new Failure("IMAGE_VERIFY_FAILED", result.statusCode() < 400);
        return new Image(intent.repository(), tag, digest, intent.size(), logs);
    }
}
