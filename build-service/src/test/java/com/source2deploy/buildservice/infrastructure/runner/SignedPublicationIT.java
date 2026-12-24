package com.source2deploy.buildservice.infrastructure.runner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.buildservice.application.port.output.BuildRunner;
import com.source2deploy.common.registry.RegistryAccess;
import com.source2deploy.event.analysis.BuildPlanDto;
import com.source2deploy.event.build.BuildGroupRef;
import com.source2deploy.event.build.BuildRequestedEvent;
import com.source2deploy.event.build.ImageEvidence;
import com.source2deploy.event.manifest.ManifestSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.images.builder.Transferable;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SignedPublicationIT {
    private static final String ZOT = "ghcr.io/project-zot/zot-linux-amd64:v2.1.14@sha256:a3cf7831fa2f14e8711973c517d84a38b390e11b465cc301bdd2817b078f498a";

    @Test
    void scanSignAndPublishWithProjectAcl(@TempDir Path dir) throws Exception {
        var mapper = new ObjectMapper();
        var keys = Files.createDirectory(dir.resolve("keys"));
        var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var project = UUID.randomUUID();
        var snapshot = UUID.randomUUID();
        var group = new BuildGroupRef(UUID.randomUUID(),"api",1,snapshot);
        var job = new BuildRequestedEvent(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),project,snapshot,
                "https://example.test/repo","main","a".repeat(40),"test","Dockerfile","test",
                BuildPlanDto.existingDockerfile(snapshot,".",".","Dockerfile",8080),Instant.now(),"b".repeat(64),
                128L,Instant.now().plusSeconds(300),"fixture",group);
        var name = group.repository("source2deploy", project);
        var tag = BuildGroupRef.tag(job.commitHash(),job.buildJobId());
        var password = UUID.randomUUID().toString();
        var hash = new BCryptPasswordEncoder().encode(password);
        var config = """
                {"distSpecVersion":"1.1.0","storage":{"rootDirectory":"/tmp/zot","gc":false},
                 "http":{"address":"0.0.0.0","port":"5000","auth":{"htpasswd":{"path":"/etc/zot/users"}},
                 "accessControl":{"repositories":{"source2deploy/%s/**":{"policies":[
                    {"users":["builder"],"actions":["read","create"]},
                    {"users":["reader"],"actions":["read"]}]}}}}}
                """.formatted(project);
        Files.write(keys.resolve(project + ".pk8"),key.getPrivate().getEncoded());
        Files.writeString(keys.resolve(project + ".basic"),"builder:" + password);
        var signer = new SignedPublisher(mapper,keys,dir.resolve("proofs"),System.getenv("BUILD_TRIVY_CACHE"));
        try (var registry = new GenericContainer<>(ZOT).withExposedPorts(5000)
                .withCopyToContainer(Transferable.of(config),"/etc/zot/config.json")
                .withCopyToContainer(Transferable.of("builder:" + hash + "\nreader:" + hash + "\n"),"/etc/zot/users")) {
            registry.start();
            var endpoint = URI.create("http://localhost:" + registry.getMappedPort(5000));
            var context = mock(BuildRunner.Context.class);
            when(context.active()).thenReturn(true);
            var intent = new AtomicReference<BuildRunner.Intent>();
            when(context.intent()).thenAnswer(call -> intent.get());
            doAnswer(call -> { intent.set(call.getArgument(0)); return null; }).when(context).beforePush(any());
            var src = Files.createDirectory(dir.resolve("src"));
            Files.writeString(src.resolve("package.json"),"{\"name\":\"s2d-fixture\",\"version\":\"1.0.0\"}");
            var file = Files.writeString(src.resolve("Dockerfile"),"FROM scratch\nCOPY package.json /app/node_modules/s2d-fixture/package.json\n");
            var tar = dir.resolve("output.tar");
            IsolatedBuilder.build(new DockerRecipe(src,file),tar,context,Map.of());
            var writer = new OciRegistry(mapper,endpoint,null).authenticated(signer,job);
            var image = writer.publish(tar,name,tag,context,"",signer,job);
            assertEquals(image.digest(),writer.publish(null,name,tag,context,"",signer,job).digest());
            var proof = mapper.readValue(dir.resolve("proofs/" + project + "/" + job.buildJobId() + ".json").toFile(),
                    ImageEvidence.Bundle.class);
            var expected = new ImageEvidence.Origin(job.buildJobId(),group,
                    new ManifestSource(project,snapshot,job.commitHash(),job.archiveChecksum(),job.sizeBytes()));
            proof.evidence().verify(mapper,expected,image.repository() + "@" + image.digest(),proof.sbom(),key.getPublic(),Instant.now());
            assertTrue(mapper.readTree(proof.sbom()).path("components").toString().contains("s2d-fixture"));
            var reader = RegistryAccess.credentials(endpoint, Files.writeString(dir.resolve("read"),"reader:" + password));
            var client = HttpClient.newHttpClient();
            assertTrue(RegistryAccess.matches(client,endpoint,name,tag,image.digest(),reader));
            assertTrue(RegistryAccess.matches(client,endpoint,name,image.digest(),image.digest(),reader));
            var other = "source2deploy/" + UUID.randomUUID() + "/api";
            var builder = signer.credentials(endpoint,project);
            denied(client,endpoint,reader,name,"new-tag","PUT",intent.get().manifest());
            denied(client,endpoint,builder,other,"cross-project","PUT",intent.get().manifest());
            denied(client,endpoint,builder,name,tag,"PUT",intent.get().manifest());
            denied(client,endpoint,builder,name,image.digest(),"DELETE",null);
            denied(client,endpoint,reader,other,tag,"GET",null);
        }
    }

    private void denied(HttpClient client, URI endpoint, String token, String name, String ref,
                        String method, byte[] manifest) throws Exception {
        var result = client.send(HttpRequest.newBuilder(endpoint.resolve("/v2/" + name + "/manifests/" + ref))
                .header("Authorization","Basic " + token)
                .header("Content-Type","application/vnd.oci.image.manifest.v1+json")
                .method(method,manifest == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(manifest))
                .build(),HttpResponse.BodyHandlers.discarding());
        assertTrue(result.statusCode()==403 || result.statusCode()==401, method + " " + ref + ": " + result.statusCode());
    }
}
