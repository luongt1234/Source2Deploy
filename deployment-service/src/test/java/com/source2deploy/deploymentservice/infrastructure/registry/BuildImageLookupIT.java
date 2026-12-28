package com.source2deploy.deploymentservice.infrastructure.registry;

import com.source2deploy.deploymentservice.domain.model.ReleaseGroup;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BuildImageLookupIT {
    private static final String ZOT = "ghcr.io/project-zot/zot-linux-amd64:v2.1.14@sha256:a3cf7831fa2f14e8711973c517d84a38b390e11b465cc301bdd2817b078f498a";
    @Test void acceptsOnlyTheExpectedRepositoryAndDigestWithoutFollowingRedirects() throws Exception {
        var project = UUID.randomUUID();
        var group = mock(ReleaseGroup.class);
        when(group.id()).thenReturn(UUID.randomUUID());
        when(group.projectId()).thenReturn(project);
        when(group.commitHash()).thenReturn("a".repeat(40));
        when(group.manifestVersion()).thenReturn(1L);
        when(group.fetchCommandId()).thenReturn(UUID.randomUUID());
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var authority = "127.0.0.1:"+server.getAddress().getPort();
        var path = "images/"+project+"/api";
        var digest = "sha256:"+"c".repeat(64);
        var count = new AtomicInteger();
        var code = new AtomicInteger(200);
        var header = new AtomicReference<>(digest);
        server.createContext("/v2/"+path+"/manifests/"+digest, exchange -> {
            try (exchange) {
                count.incrementAndGet();
                if (header.get()!=null) exchange.getResponseHeaders().add("Docker-Content-Digest",header.get());
                if (code.get()==307) exchange.getResponseHeaders().add("Location","/redirect");
                exchange.sendResponseHeaders("HEAD".equals(exchange.getRequestMethod()) ? code.get() : 405,-1);
            }
        });
        server.createContext("/redirect", exchange -> {
            try (exchange) {
                count.incrementAndGet();
                exchange.sendResponseHeaders(200,-1);
            }
        });
        server.start();
        try {
            var lookup = new BuildImageLookup("http://"+authority,"images",project+"@"+group.commitHash());
            var child = new ReleaseGroup.Child(UUID.randomUUID(),"api","BUILD_SUCCEEDED",UUID.randomUUID(),
                    authority+"/"+path,digest,null,1,List.of());
            assertTrue(lookup.trusted(group));
            assertTrue(lookup.available(group,child));
            for (int status : List.of(401,404,429,503,307)) {
                code.set(status);
                assertFalse(lookup.available(group,child));
            }
            code.set(200);
            header.set(null);
            assertFalse(lookup.available(group,child));
            header.set("sha256:"+"d".repeat(64));
            assertFalse(lookup.available(group,child));
            var wrong = new BuildImageLookup("http://"+authority,"other","");
            assertFalse(wrong.trusted(group));
            assertFalse(wrong.available(group,child));
            assertEquals(8,count.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void verifiesManifestOnAuthenticatedZotRegistry(@TempDir Path dir) throws Exception {
        var project = UUID.randomUUID();
        var otherProject = UUID.randomUUID();
        var group = mock(ReleaseGroup.class);
        when(group.id()).thenReturn(UUID.randomUUID());
        when(group.projectId()).thenReturn(project);
        when(group.commitHash()).thenReturn("b".repeat(40));
        when(group.manifestVersion()).thenReturn(1L);
        when(group.fetchCommandId()).thenReturn(UUID.randomUUID());

        var password = UUID.randomUUID().toString();
        var hash = new BCryptPasswordEncoder().encode(password);
        var zotConfig = """
                {"distSpecVersion":"1.1.0","storage":{"rootDirectory":"/tmp/zot","gc":false},
                 "http":{"address":"0.0.0.0","port":"5000","auth":{"htpasswd":{"path":"/etc/zot/users"}},
                 "accessControl":{"repositories":{"source2deploy/%s/**":{"policies":[
                    {"users":["builder"],"actions":["read","create"]},
                    {"users":["reader"],"actions":["read"]}]}}}}}
                """.formatted(project);

        try (var zot = new GenericContainer<>(ZOT).withExposedPorts(5000)
                .withCopyToContainer(Transferable.of(zotConfig), "/etc/zot/config.json")
                .withCopyToContainer(Transferable.of("builder:" + hash + "\nreader:" + hash + "\n"), "/etc/zot/users")
                .waitingFor(Wait.forHttp("/v2/").forStatusCodeMatching(s -> s == 200 || s == 401))) {
            zot.start();
            var authority = "127.0.0.1:" + zot.getMappedPort(5000);
            var endpoint = URI.create("http://" + authority);
            var repo = "source2deploy/" + project + "/api";

            // Push a minimal valid OCI manifest + config blob as builder
            var http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
            var builderAuth = "Basic " + Base64.getEncoder()
                    .encodeToString(("builder:" + password).getBytes(StandardCharsets.UTF_8));
            byte[] emptyConfig = "{}".getBytes(StandardCharsets.UTF_8);
            String configDigest = "sha256:" + HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(emptyConfig));
            var init = http.send(HttpRequest.newBuilder(endpoint.resolve("/v2/" + repo + "/blobs/uploads/"))
                    .header("Authorization", builderAuth)
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding());
            assertEquals(202, init.statusCode());
            var location = init.headers().firstValue("Location").orElseThrow();
            var uploadUri = endpoint.resolve(location + (location.contains("?") ? "&" : "?") + "digest=" + configDigest);
            var putBlob = http.send(HttpRequest.newBuilder(uploadUri)
                    .header("Authorization", builderAuth)
                    .header("Content-Type", "application/octet-stream")
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(emptyConfig)).build(), HttpResponse.BodyHandlers.discarding());
            assertEquals(201, putBlob.statusCode());

            byte[] manifest = ("""
                    {"schemaVersion":2,"mediaType":"application/vnd.oci.image.manifest.v1+json",
                     "config":{"mediaType":"application/vnd.oci.image.config.v1+json","digest":"%s","size":%d},
                     "layers":[]}
                    """).formatted(configDigest, emptyConfig.length).getBytes(StandardCharsets.UTF_8);
            String manifestDigest = "sha256:" + HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(manifest));
            var putManifest = http.send(HttpRequest.newBuilder(endpoint.resolve("/v2/" + repo + "/manifests/v1"))
                    .header("Authorization", builderAuth)
                    .header("Content-Type", "application/vnd.oci.image.manifest.v1+json")
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(manifest)).build(), HttpResponse.BodyHandlers.discarding());
            assertEquals(201, putManifest.statusCode());

            var child = new ReleaseGroup.Child(UUID.randomUUID(), "api", "BUILD_SUCCEEDED", UUID.randomUUID(),
                    authority + "/" + repo, manifestDigest, null, 1, List.of());

            // Anonymous lookup fails against authenticated Zot
            var anon = new BuildImageLookup(endpoint.toString(), "source2deploy", project + "@" + group.commitHash());
            assertFalse(anon.available(group, child));

            // Authenticated reader lookup succeeds against Zot
            var trust = Files.createDirectory(dir.resolve("trust"));
            Files.writeString(trust.resolve(project + ".basic"), "reader:" + password + "\n");
            var authed = new BuildImageLookup(endpoint.toString(), "source2deploy",
                    project + "@" + group.commitHash(), trust.toString());
            assertTrue(authed.available(group, child));

            // Other project denied even with valid reader credentials
            var otherGroup = mock(ReleaseGroup.class);
            when(otherGroup.id()).thenReturn(UUID.randomUUID());
            when(otherGroup.projectId()).thenReturn(otherProject);
            when(otherGroup.commitHash()).thenReturn("b".repeat(40));
            when(otherGroup.manifestVersion()).thenReturn(1L);
            when(otherGroup.fetchCommandId()).thenReturn(UUID.randomUUID());
            Files.writeString(trust.resolve(otherProject + ".basic"), "reader:" + password + "\n");
            var otherChild = new ReleaseGroup.Child(UUID.randomUUID(), "api", "BUILD_SUCCEEDED", UUID.randomUUID(),
                    authority + "/source2deploy/" + otherProject + "/api", manifestDigest, null, 1, List.of());
            assertFalse(authed.available(otherGroup, otherChild));
        }
    }
}
