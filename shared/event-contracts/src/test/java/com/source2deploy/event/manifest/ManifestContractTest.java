package com.source2deploy.event.manifest;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.source2deploy.event.analysis.BuildConfigurationDto;
import com.source2deploy.event.analysis.BuildPlanDto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ManifestContractTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final UUID snapshot = UUID.randomUUID();
    private final ManifestSource source = new ManifestSource(
            UUID.randomUUID(), snapshot, "a".repeat(40), "b".repeat(64), 1024);
    private final ManifestAnalysisRef ref = new ManifestAnalysisRef(
            UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());

    private ServiceDefinition api() {
        return new ServiceDefinition("api", ServiceDefinition.Kind.APPLICATION,
                BuildPlanDto.existingDockerfile(snapshot, "api", ".", "api/Dockerfile", 8080),
                List.of("common"), List.of(), List.of("worker"), ServiceDefinition.Visibility.PUBLIC,
                new ServiceDefinition.Readiness("/ready", 30),
                Map.of("DB_PASSWORD", "s2d-secret://" + ref.deploymentId() + "/DB_PASSWORD"));
    }

    private DeploymentManifest draft() {
        var config = new BuildConfigurationDto("node:22-alpine", "npm ci", "node worker.js",
                8081, Map.of("NODE_VERSION", "22"));
        var worker = new ServiceDefinition("worker", ServiceDefinition.Kind.WORKER,
                BuildPlanDto.generatedConfig(snapshot, "worker", "worker", config, 8081),
                List.of(), List.of(), List.of(), ServiceDefinition.Visibility.INTERNAL, null, Map.of());
        return new DeploymentManifest(1, 7, source, List.of(api(), worker));
    }

    @Test
    void proposalAndApprovalHaveSeparateWireTypesAndImmutableContents() throws Exception {
        var manifest = draft();
        var evidence = new ManifestProposedEvent.Finding("api", "api/pom.xml", "MAVEN", 90,
                List.of("Confirm public access"), List.of("visibility"));
        var proposed = new ManifestProposedEvent(ref, manifest, List.of(evidence), Instant.now());
        var approved = new ApprovedRelease(ref.releaseGroupId(), manifest, "staging",
                List.of("api", "worker"), ApprovedRelease.FailurePolicy.ALL_OR_NOTHING, 2);
        for (var value : List.of(
                new ManifestAnalysisRequestedEvent(ref, source, "s3://bucket/repo.tar.gz", Instant.now()),
                proposed, new ManifestAnalysisFailedEvent(ref, source, "EMPTY_REPOSITORY", Instant.now()),
                approved)) {
            assertEquals(value, json.readValue(json.writeValueAsBytes(value), value.getClass()));
        }
        assertThrows(JsonProcessingException.class,
                () -> json.readValue(json.writeValueAsBytes(proposed), ApprovedRelease.class));
        assertThrows(UnsupportedOperationException.class, () -> manifest.services().clear());
        assertThrows(UnsupportedOperationException.class, () -> evidence.warnings().clear());
        assertThrows(UnsupportedOperationException.class, () -> api().configRefs().clear());
        var mutable = new ArrayList<>(manifest.services());
        var copy = new DeploymentManifest(1, 8, source, mutable);
        mutable.clear();
        assertEquals(2, copy.services().size());
    }

    @ParameterizedTest
    @ValueSource(strings = {"schema", "revision", "empty", "duplicate", "snapshot", "planSchema",
            "port", "portMismatch", "secret", "buildSecret", "checksum", "size", "commit",
            "invalidKey", "missingFile", "path", "readiness", "wrongRef", "versionValue", "packageManager"})
    void malformedManifestIsRejectedAtDecode(String scenario) {
        ObjectNode doc = json.valueToTree(draft());
        ObjectNode api = (ObjectNode) doc.at("/services/0");
        ObjectNode plan = (ObjectNode) api.get("buildPlan");
        ObjectNode sourceNode = (ObjectNode) doc.get("source");
        switch (scenario) {
            case "schema" -> doc.put("schemaVersion", 2);
            case "revision" -> doc.put("manifestVersion", 0);
            case "empty" -> doc.putArray("services");
            case "duplicate" -> ((ObjectNode) doc.at("/services/1")).put("serviceKey", "api");
            case "snapshot" -> plan.put("sourceSnapshotId", UUID.randomUUID().toString());
            case "planSchema" -> plan.put("schemaVersion", 2);
            case "port" -> plan.put("targetPort", 65536);
            case "portMismatch" -> ((ObjectNode) doc.at("/services/1/buildPlan/buildConfiguration"))
                    .put("targetPort", 0);
            case "secret" -> api.putObject("configRefs").put("DB_PASSWORD", "plaintext");
            case "wrongRef" -> api.putObject("configRefs").put("DB_PASSWORD",
                    "s2d-secret://" + ref.deploymentId() + "/OTHER");
            case "versionValue" -> ((ObjectNode) doc.at("/services/1/buildPlan/buildConfiguration/buildArgs"))
                    .put("NODE_VERSION", "plaintext");
            case "packageManager" -> ((ObjectNode) doc.at("/services/1/buildPlan/buildConfiguration/buildArgs"))
                    .put("PACKAGE_MANAGER", "plaintext");
            case "buildSecret" -> ((ObjectNode) doc.at("/services/1/buildPlan/buildConfiguration/buildArgs"))
                    .put("API_TOKEN", "plaintext");
            case "checksum" -> sourceNode.put("archiveChecksum", "bad");
            case "size" -> sourceNode.put("sizeBytes", -1);
            case "commit" -> sourceNode.put("commitHash", "main");
            case "invalidKey" -> api.put("serviceKey", "../api");
            case "missingFile" -> plan.remove("dockerfilePath");
            case "path" -> plan.put("buildContext", "../");
            case "readiness" -> ((ObjectNode) api.get("readiness")).put("timeoutSeconds", -1);
            default -> fail(scenario);
        }
        assertThrows(JsonProcessingException.class, () -> json.treeToValue(doc, DeploymentManifest.class));
    }

    @Test
    void selectionMustBeNonEmptyUniqueAndKnownWithPositiveConcurrency() {
        var policy = ApprovedRelease.FailurePolicy.ALL_OR_NOTHING;
        for (var keys : List.of(List.<String>of(), List.of("typo"), List.of("api", "api"))) {
            assertThrows(IllegalArgumentException.class,
                    () -> new ApprovedRelease(ref.releaseGroupId(), draft(), "dev", keys, policy, 1));
        }
        assertThrows(IllegalArgumentException.class,
                () -> new ApprovedRelease(ref.releaseGroupId(), draft(), "dev", List.of("worker"), policy, 0));
        assertDoesNotThrow(() -> new ApprovedRelease(ref.releaseGroupId(), draft(), "dev",
                List.of("worker"), policy, 1));
        var partial = new ApprovedRelease(ref.releaseGroupId(), draft(), "dev",
                List.of("api", "worker"), ApprovedRelease.FailurePolicy.PARTIAL, 2, true);
        assertEquals(ApprovedRelease.FailurePolicy.PARTIAL,
                assertDoesNotThrow(() -> json.readValue(json.writeValueAsString(partial), ApprovedRelease.class)).failurePolicy());
        assertDoesNotThrow(() -> new com.source2deploy.event.build.ReleaseBuildProgressEvent(
                ref.releaseGroupId(), UUID.randomUUID(), "api", UUID.randomUUID(), 1, "FAILED",
                "PARTIALLY_FAILED", Map.of("FAILED", 1L, "BUILD_SUCCEEDED", 1L), List.of("api")));
    }

    @Test
    void supportsPolyrepoMultiSnapshotManifestAndMultiCommitTrustPin() throws Exception {
        UUID projectId = source.projectId();
        var secondSource = new ManifestSource(projectId, UUID.randomUUID(), "b".repeat(40), "d".repeat(64), 2048L);
        var apiPlan = BuildPlanDto.existingDockerfile(source.sourceSnapshotId(), ".", ".", "Dockerfile", 8080);
        var workerPlan = BuildPlanDto.existingDockerfile(secondSource.sourceSnapshotId(), ".", ".", "Dockerfile", 8081);
        var api = new ServiceDefinition("api", ServiceDefinition.Kind.APPLICATION, apiPlan, List.of(), List.of(),
                List.of("worker"), ServiceDefinition.Visibility.PUBLIC, new ServiceDefinition.Readiness("/health", 30), Map.of());
        var worker = new ServiceDefinition("worker", ServiceDefinition.Kind.WORKER, workerPlan, List.of(), List.of(),
                List.of(), ServiceDefinition.Visibility.INTERNAL, null, Map.of());

        var polyManifest = new DeploymentManifest(1, 1, source, List.of(api, worker),
                Map.of("api", source, "worker", secondSource));
        var roundTrip = json.readValue(json.writeValueAsString(polyManifest), DeploymentManifest.class);
        assertEquals(polyManifest, roundTrip);
        assertEquals(source, roundTrip.sourceFor(api));
        assertEquals(secondSource, roundTrip.sourceFor(worker));

        // Cross-project source in manifest must be rejected
        var foreignSource = new ManifestSource(UUID.randomUUID(), UUID.randomUUID(), "c".repeat(40), "e".repeat(64), 512L);
        assertThrows(IllegalArgumentException.class, () -> new DeploymentManifest(1, 1, source, List.of(api),
                Map.of("api", source, "other", foreignSource)));

        // Unknown snapshot in a service buildPlan must be rejected
        var strayPlan = BuildPlanDto.existingDockerfile(UUID.randomUUID(), ".", ".", "Dockerfile", 8082);
        var stray = new ServiceDefinition("stray", ServiceDefinition.Kind.APPLICATION, strayPlan, List.of(), List.of(),
                List.of(), ServiceDefinition.Visibility.INTERNAL, null, Map.of());
        assertThrows(IllegalArgumentException.class, () -> new DeploymentManifest(1, 1, source, List.of(api, stray),
                Map.of("api", source, "worker", secondSource)));

        // Comma-separated multi-commit pin supports polyrepo commits
        String pin = projectId + "@" + source.commitHash() + "," + projectId + "@" + secondSource.commitHash();
        assertTrue(com.source2deploy.event.build.BuildGroupRef.trusted(pin, projectId, source.commitHash()));
        assertTrue(com.source2deploy.event.build.BuildGroupRef.trusted(pin, projectId, secondSource.commitHash()));
        assertFalse(com.source2deploy.event.build.BuildGroupRef.trusted(pin, projectId, "f".repeat(40)));
    }
}
