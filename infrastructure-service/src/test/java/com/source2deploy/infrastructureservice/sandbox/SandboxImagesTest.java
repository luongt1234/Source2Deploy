package com.source2deploy.infrastructureservice.sandbox;

import com.source2deploy.event.build.ImageEvidence;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent.Workload;
import com.source2deploy.event.manifest.ServiceDefinition.Visibility;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

class SandboxImagesTest {
    @TempDir Path dir;
    ImageProofFixture fixture;
    SandboxImages guard;
    ImageEvidence.Origin origin;
    GroupInfrastructureRequestedEvent cmd;
    String image;

    @BeforeEach
    void setup() throws Exception {
        fixture = new ImageProofFixture(dir, UUID.randomUUID());
        image = fixture.registry + "/" + fixture.project + "/api@sha256:" + "a".repeat(64);
        origin = fixture.sign("api",image);
        cmd = request(origin,image);
        guard = new SandboxImages(mock(JdbcTemplate.class),fixture.mapper,fixture.registry,"http",
                fixture.evidence.toString(),fixture.trust.toString());
    }

    GroupInfrastructureRequestedEvent request(ImageEvidence.Origin value, String ref) {
        return new GroupInfrastructureRequestedEvent(UUID.randomUUID(),fixture.release,1,fixture.project,
                "test",Map.of("api",ref),Map.of("api",new Workload(8080,Visibility.INTERNAL,null,Map.of(),value)));
    }

    @AfterEach
    void tearDown() { fixture.close(); }

    void rejected(String code, GroupInfrastructureRequestedEvent request) {
        assertEquals(code,assertThrows(SandboxPolicy.Denied.class,()->guard.verify(request)).getMessage());
    }

    @Test
    void validDigestRequiresProtectedJobTagAndReadPermission() throws Exception {
        guard.verify(cmd);
        Files.writeString(fixture.trust.resolve(fixture.project + ".basic"),"reader:wrong");
        rejected("REGISTRY_DENIED",cmd);
        Files.writeString(fixture.trust.resolve(fixture.project + ".basic"),"reader:fixture");
        fixture.refs.replaceAll((k,v) -> k.contains("/sha-") ? "sha256:" + "b".repeat(64) : v);
        rejected("REGISTRY_DENIED",cmd);
        fixture.refs.clear();
        rejected("REGISTRY_DENIED",cmd);
    }

    @Test
    void missingProofWrongProjectKeyAndDigestAreRejected() throws Exception {
        rejected("IMAGE_REJECTED",request(null,image));
        rejected("IMAGE_REJECTED",request(origin,image.replace("a".repeat(64),"b".repeat(64))));
        rejected("IMAGE_REJECTED",request(new ImageEvidence.Origin(UUID.randomUUID(),origin.group(),origin.source()),image));
        Files.write(fixture.trust.resolve(fixture.project + ".pub"),
                KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic().getEncoded());
        rejected("IMAGE_REJECTED",cmd);
        Files.delete(fixture.file(origin));
        rejected("IMAGE_REJECTED",cmd);
    }

    @Test
    void signatureAndSbomSubstitutionAreDetected() throws Exception {
        var file = fixture.file(origin).toFile();
        var bundle = fixture.mapper.readValue(file, ImageEvidence.Bundle.class);
        bundle.sbom()[0] ^= 1;
        fixture.mapper.writeValue(file,bundle);
        rejected("IMAGE_REJECTED",cmd);
        bundle.sbom()[0] ^= 1;
        bundle.evidence().signature()[1] ^= 1;
        fixture.mapper.writeValue(file,bundle);
        rejected("IMAGE_REJECTED",cmd);
    }

    @Test
    void signedButStaleOrUntrustedBuilderIsBlocked() throws Exception {
        var now = java.time.Instant.now().getEpochSecond();
        var wrongSource = new ImageEvidence.Origin(origin.buildJobId(),origin.group(),
                new com.source2deploy.event.manifest.ManifestSource(fixture.project,fixture.snapshot,
                        "d".repeat(40),"b".repeat(64),100));
        for (String reason : new String[]{"builder","scan","database","scope","policy","scanner","clock","risk","empty"}) {
            byte[] sbom = switch (reason) {
                case "risk" -> """
                    {"bomFormat":"CycloneDX","components":[{"name":"demo"}],"vulnerabilities":[{"id":"fixture"}]}
                    """.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                case "empty" -> "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                default -> fixture.inventory;
            };
            var value = new ImageEvidence.Statement(reason.equals("scope") ? wrongSource : origin,image,
                    reason.equals("builder") ? "local" : "isolated",
                    reason.equals("scanner") ? "another" : ImageEvidence.SCANNER,
                    reason.equals("policy") ? "old" : ImageEvidence.POLICY,
                    reason.equals("scan") ? now - 90000 : reason.equals("clock") ? now + 120 : now,
                    reason.equals("database") ? now - 180000 : now - 100000,ImageEvidence.hash(sbom));
            fixture.mapper.writeValue(fixture.file(origin).toFile(), new ImageEvidence.Bundle(
                    ImageEvidence.sign(fixture.mapper,value,fixture.key.getPrivate()),sbom));
            rejected("IMAGE_REJECTED",cmd);
        }
    }

    @Test
    void polyrepoAcceptsDistinctSnapshotsInSameProjectAndRejectsMismatchedSameSnapshot() throws Exception {
        String workerImage = fixture.registry + "/" + fixture.project + "/worker@sha256:" + "c".repeat(64);
        var workerSource = new com.source2deploy.event.manifest.ManifestSource(
                fixture.project, UUID.randomUUID(), "d".repeat(40), "e".repeat(64), 200);
        var workerOrigin = fixture.sign("worker", workerImage, fixture.release, workerSource);

        var polyCmd = new GroupInfrastructureRequestedEvent(UUID.randomUUID(), fixture.release, 1, fixture.project,
                "test", Map.of("api", image, "worker", workerImage),
                Map.of(
                        "api", new Workload(8080, Visibility.INTERNAL, null, Map.of(), origin),
                        "worker", new Workload(8081, Visibility.INTERNAL, null, Map.of(), workerOrigin)));
        guard.verify(polyCmd);

        // Same sourceSnapshotId with a conflicting commitHash must still be rejected
        var conflictingSource = new com.source2deploy.event.manifest.ManifestSource(
                fixture.project, fixture.snapshot, "f".repeat(40), "b".repeat(64), 100);
        var conflictingOrigin = fixture.sign("worker", workerImage, fixture.release, conflictingSource);
        var conflictCmd = new GroupInfrastructureRequestedEvent(UUID.randomUUID(), fixture.release, 1, fixture.project,
                "test", Map.of("api", image, "worker", workerImage),
                Map.of(
                        "api", new Workload(8080, Visibility.INTERNAL, null, Map.of(), origin),
                        "worker", new Workload(8081, Visibility.INTERNAL, null, Map.of(), conflictingOrigin)));
        rejected("IMAGE_REJECTED", conflictCmd);
    }
}
