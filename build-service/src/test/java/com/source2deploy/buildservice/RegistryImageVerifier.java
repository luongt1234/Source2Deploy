package com.source2deploy.buildservice;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import java.net.*;
import java.net.http.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.io.*;
import java.nio.charset.StandardCharsets;
import org.apache.commons.compress.archivers.tar.*;

record RegistryImageVerifier(java.nio.file.Path tmp) {
    private void add(TarArchiveOutputStream tar, String name, byte[] data) throws IOException {
        var file = new TarArchiveEntry(name);
        file.setSize(data.length);
        tar.putArchiveEntry(file);
        tar.write(data);
        tar.closeArchiveEntry();
    }

    // Docker Desktop's daemon may have a different loopback interface. Fetch by digest from the
    // test JVM.
    void importVerified(String repo, String digest, String local) throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var client = HttpClient.newHttpClient();
        String base = "http://" + repo.replaceFirst("/", "/v2/") + "/";
        var archive = tmp.resolve("image.tar");
        try (var tar = new TarArchiveOutputStream(java.nio.file.Files.newOutputStream(archive))) {
            var manifest =
                    client.send(
                            HttpRequest.newBuilder(URI.create(base + "manifests/" + digest))
                                    .header("Accept", "application/vnd.oci.image.manifest.v1+json")
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, manifest.statusCode());
            assertEquals(
                    digest,
                    "sha256:"
                            + HexFormat.of()
                                    .formatHex(
                                            MessageDigest.getInstance("SHA-256")
                                                    .digest(manifest.body())));
            var spec = mapper.readTree(manifest.body());
            var blobs = new ArrayList<String>();
            blobs.add(spec.path("config").path("digest").asText());
            spec.path("layers").forEach(l -> blobs.add(l.path("digest").asText()));
            for (String sha : new LinkedHashSet<>(blobs)) {
                var bytes =
                        client.send(
                                        HttpRequest.newBuilder(URI.create(base + "blobs/" + sha))
                                                .build(),
                                        HttpResponse.BodyHandlers.ofByteArray())
                                .body();
                assertEquals(
                        sha,
                        "sha256:"
                                + HexFormat.of()
                                        .formatHex(
                                                MessageDigest.getInstance("SHA-256")
                                                        .digest(bytes)));
                // Check the config (including history) and each layer, even files deleted by later layers.
                checkCanaries(bytes);
                add(tar, sha.substring(7), bytes);
            }
            add(
                    tar,
                    "manifest.json",
                    mapper.writeValueAsBytes(
                            List.of(
                                    Map.of(
                                            "Config",
                                            blobs.getFirst().substring(7),
                                            "RepoTags",
                                            List.of(local),
                                            "Layers",
                                            blobs.stream()
                                                    .skip(1)
                                                    .map(x -> x.substring(7))
                                                    .toList()))));
        }
        docker("load", "-i", archive.toString());
    }

    static void checkCanaries(byte[] data) throws IOException {
        var raw = new ByteArrayInputStream(data);
        boolean gzip = data.length > 1 && data[0] == 0x1f && data[1] == (byte) 0x8b;
        try (InputStream input = gzip ? new java.util.zip.GZIPInputStream(raw) : raw) {
            byte[] block = new byte[65536];
            String tail = "";
            long total = 0;
            for (int n; (n = input.read(block)) != -1;) {
                if ((total += n) > (1L << 30)) throw new IOException("Test layer exceeds 1 GiB");
                String part = tail + new String(block, 0, n, StandardCharsets.ISO_8859_1);
                assertFalse(part.contains("s2d-private-canary") || part.contains("s2d-output-canary"),
                        "Fixture secret found in image config or layer");
                tail = part.substring(Math.max(0, part.length() - 32));
            }
        }
    }

    void checkHttp(UUID job, String repo, String digest, String expected) throws Exception {
        String ref = "s2d-test:" + job;
        importVerified(repo, digest, ref);
        String name = "s2d-smoke-" + job;
        try {
            docker("run", "--pull=never", "--name", name, "--detach", "-p", "127.0.0.1::8080", ref);
            String addr = docker("port", name, "8080/tcp").trim();
            var client = HttpClient.newHttpClient();
            await().ignoreExceptions()
                    .atMost(Duration.ofSeconds(25))
                    .until(() -> {
                        var response = client.send(HttpRequest.newBuilder(URI.create("http://" + addr + "/"))
                                .timeout(Duration.ofSeconds(3)).GET().build(), HttpResponse.BodyHandlers.ofString());
                        return response.statusCode() == 200 && expected.equals(response.body().trim());
                    });
        } finally {
            docker("rm", "-f", name);
            docker("image", "rm", ref);
        }
    }

    static String docker(String... args) throws Exception {
        var command = new ArrayList<>(List.of("docker"));
        command.addAll(Arrays.asList(args));
        var p = new ProcessBuilder(command).redirectErrorStream(true).start();
        var data = new ByteArrayOutputStream();
        var drain =
                Thread.startVirtualThread(
                        () -> {
                            try {
                                p.getInputStream().transferTo(data);
                            } catch (IOException ignored) {
                            }
                        });
        if (!p.waitFor(90, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            fail("Docker timeout");
        }
        drain.join();
        String output = data.toString(StandardCharsets.UTF_8);
        assertEquals(0, p.exitValue(), output);
        return output;
    }
}
