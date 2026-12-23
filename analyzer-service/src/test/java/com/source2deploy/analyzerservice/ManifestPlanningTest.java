package com.source2deploy.analyzerservice;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.analyzerservice.application.service.ManifestPlanner;
import com.source2deploy.analyzerservice.domain.detector.ProjectAnalysisEngine;
import com.source2deploy.analyzerservice.domain.model.BuildSettings;
import com.source2deploy.event.manifest.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ManifestPlanningTest {
    @TempDir Path root;

    static ManifestProposedEvent propose(ProjectAnalysisEngine.Discovery discovery) {
        var ref = new ManifestAnalysisRef(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        var source = new ManifestSource(UUID.randomUUID(), UUID.randomUUID(), "a".repeat(40), "b".repeat(64), 1024);
        var request = new ManifestAnalysisRequestedEvent(ref, source, "snapshot.zip", Instant.now());
        return new ManifestPlanner().propose(request, 2, discovery);
    }

    private ManifestProposedEvent plan(String compose, Map<String, BuildSettings> settings) throws IOException {
        for (String key : List.of("api", "worker")) {
            Files.writeString(Files.createDirectories(root.resolve(key)).resolve("Dockerfile"), "FROM nginx\nEXPOSE 8080");
        }
        Files.writeString(root.resolve("compose.yml"), compose);
        return propose(new ProjectAnalysisEngine().discover(root, settings));
    }

    @Test
    void contactsAndExternalDependenciesAreEvidenceOnly() throws Exception {
        var result = plan("""
                services:
                  api:
                    build: api
                    depends_on: [db]
                    environment:
                      BACKEND: http://worker:3000/private?token=hidden
                      DB: jdbc:postgresql://db:5432/data
                      REDIS: redis://cache
                      KAFKA_BOOTSTRAP_SERVERS: kafka:9092
                      SECRET: https://user:hidden@example.org
                  worker:
                    build: worker
                    environment: [API=https://api]
                  db: {image: postgres}
                """, Map.of());
        assertEquals(2, result.draft().services().size());
        var api = result.draft().services().getFirst();
        assertEquals(List.of("service_started", "api", "database", "cache", "broker"),
                api.runtimeLinks().stream().map(ServiceDefinition.RuntimeLink::relation).toList());
        assertTrue(result.draft().services().stream().allMatch(s -> s.readyAfter().isEmpty() && s.buildDependsOn().isEmpty()));
        var mapper = new ObjectMapper().findAndRegisterModules();
        String json = mapper.writeValueAsString(result);
        assertFalse(json.contains("hidden"));
        assertEquals(result, mapper.readValue(json, ManifestProposedEvent.class));
    }

    @Test
    void healthWaitCanBeOverriddenWithoutLosingItsEvidence() throws IOException {
        String compose = """
                services:
                  api:
                    build: api
                    depends_on:
                      worker: {condition: service_healthy}
                  worker: {build: worker}
                """;
        var draft = plan(compose, Map.of()).draft();
        assertEquals(List.of("worker"), draft.services().getFirst().readyAfter());
        assertThrows(IllegalArgumentException.class, () -> new ApprovedRelease(UUID.randomUUID(), draft, "dev",
                List.of("api"), ApprovedRelease.FailurePolicy.ALL_OR_NOTHING, 1));
        var edited = plan(compose, Map.of("api", new BuildSettings(null, null, null, List.of())));
        var api = edited.draft().services().getFirst();
        assertTrue(api.readyAfter().isEmpty());
        assertEquals("compose.yml", api.runtimeLinks().getFirst().evidencePath());
        assertTrue(edited.findings().stream().anyMatch(f -> f.detector().equals("CONFIRMED_DEPENDENCIES")));
    }

    @Test
    void missingRequiredTargetAndCyclesAreActionable() {
        String cycle = """
                services:
                  api: {build: api, depends_on: [worker]}
                  worker: {build: worker, depends_on: [api]}
                """;
        var missing = assertThrows(IllegalArgumentException.class, () -> plan(cycle.replace("[api]", "[missing]"), Map.of()));
        assertTrue(missing.getMessage().contains("missing"));
        var loop = assertThrows(IllegalArgumentException.class, () -> plan(cycle, Map.of()));
        assertTrue(loop.getMessage().contains("api -> worker -> api"), loop.getMessage());
        var wait = new BuildSettings(null, null, null, List.of("absent"));
        var invalid = assertThrows(IllegalArgumentException.class, () -> plan(cycle, Map.of("worker", wait)));
        assertTrue(invalid.getMessage().contains("absent"));
    }

    @Test
    void artifactDependenciesCannotReachScheduling() {
        var dependency = new BuildSettings(null, null, List.of("worker"), null);
        String compose = "services: {api: {build: api}, worker: {build: worker}}";
        var cycle = assertThrows(IllegalArgumentException.class, () -> plan(compose, Map.of(
                "api", dependency, "worker", new BuildSettings(null, null, List.of("api"), null))));
        assertTrue(cycle.getMessage().contains("api -> worker -> api"));
        var unsupported = assertThrows(IllegalArgumentException.class, () -> plan(compose, Map.of("api", dependency)));
        assertTrue(unsupported.getMessage().contains("UNSUPPORTED_BUILD_ARTIFACT"));
    }
}
