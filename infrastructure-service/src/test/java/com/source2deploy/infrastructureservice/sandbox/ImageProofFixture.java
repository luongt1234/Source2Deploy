package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.build.BuildGroupRef;
import com.source2deploy.event.build.ImageEvidence;
import com.source2deploy.event.manifest.ManifestSource;
import com.sun.net.httpserver.HttpServer;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

class ImageProofFixture implements AutoCloseable {
    final HttpServer server;
    final Map<String,String> refs = new ConcurrentHashMap<>();
    final KeyPair key;
    final String registry;
    final UUID project;
    final UUID release = UUID.randomUUID();
    final UUID snapshot = UUID.randomUUID();
    final Path trust;
    final Path evidence;
    final ObjectMapper mapper = new ObjectMapper();
    final byte[] inventory = """
            {"bomFormat":"CycloneDX","components":[{"name":"fixture","version":"1.0"}]}
            """.getBytes(java.nio.charset.StandardCharsets.UTF_8);

    ImageProofFixture(Path root, UUID project) throws Exception {
        this.project = project;
        trust = Files.createDirectory(root.resolve("trust"));
        evidence = Files.createDirectory(root.resolve("proofs"));
        Files.createDirectory(evidence.resolve(project.toString()));
        key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Files.write(trust.resolve(project + ".pub"),key.getPublic().getEncoded());
        Files.writeString(trust.resolve(project + ".basic"),"reader:fixture");
        server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        registry = "127.0.0.1:" + server.getAddress().getPort() + "/source2deploy";
        server.createContext("/v2/", exchange -> {
            var digest = refs.get(exchange.getRequestURI().getPath());
            if (!"Basic cmVhZGVyOmZpeHR1cmU=".equals(exchange.getRequestHeaders().getFirst("Authorization")))
                exchange.sendResponseHeaders(403,-1);
            else if (digest == null) exchange.sendResponseHeaders(404,-1);
            else {
                exchange.getResponseHeaders().set("Docker-Content-Digest",digest);
                exchange.sendResponseHeaders(200,-1);
            }
            exchange.close();
        });
        server.start();
    }

    ImageEvidence.Origin sign(String service, String image) throws Exception {
        return sign(service,image,release);
    }

    ImageEvidence.Origin sign(String service, String image, UUID release) throws Exception {
        return sign(service,image,release,new ManifestSource(project,snapshot,"a".repeat(40),"b".repeat(64),100));
    }

    ImageEvidence.Origin sign(String service, String image, UUID release, ManifestSource source) throws Exception {
        var origin = new ImageEvidence.Origin(UUID.randomUUID(),
                new BuildGroupRef(release,service,1,source.sourceSnapshotId()),source);
        var now = Instant.now().getEpochSecond();
        var proof = new ImageEvidence.Statement(origin,image,"isolated",ImageEvidence.SCANNER,ImageEvidence.POLICY,
                now,now-60,ImageEvidence.hash(inventory));
        mapper.writeValue(file(origin).toFile(),new ImageEvidence.Bundle(ImageEvidence.sign(mapper,proof,key.getPrivate()),inventory));
        var path = "/v2/source2deploy/" + project + "/" + service + "/manifests/";
        var digest = image.substring(image.indexOf('@')+1);
        refs.put(path + digest,digest);
        refs.put(path + BuildGroupRef.tag(origin.source().commitHash(),origin.buildJobId()),digest);
        return origin;
    }

    Path file(ImageEvidence.Origin origin) {
        return evidence.resolve(project.toString()).resolve(origin.buildJobId()+".json");
    }

    @Override
    public void close() { server.stop(0); }
}
