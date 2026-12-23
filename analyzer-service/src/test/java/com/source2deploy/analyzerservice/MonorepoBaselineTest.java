package com.source2deploy.analyzerservice;

import com.source2deploy.analyzerservice.domain.detector.ProjectAnalysisEngine;
import com.source2deploy.analyzerservice.domain.model.RepositoryComponent;
import com.source2deploy.analyzerservice.domain.model.CandidateApplication;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static com.source2deploy.analyzerservice.domain.model.RepositoryComponent.Kind.*;

class MonorepoBaselineTest {
    private final ProjectAnalysisEngine engine = new ProjectAnalysisEngine();
    private final UUID snapshot = UUID.randomUUID();
    @TempDir Path repo;

    @BeforeEach
    void prepareFixture() throws IOException {
        // Hide nested manifests from scans of Source2Deploy itself.
        Path source = Path.of("src/test/resources/monorepo");
        try (var files = Files.walk(source)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path dest = repo.resolve(source.relativize(file).toString().replaceFirst("\\.in$", ""));
                Files.createDirectories(dest.getParent());
                Files.copy(file, dest);
            }
        }
    }

    @Test
    void discoveryClassifiesAllSixRootsAndExplainsEveryDecision() {
        var discovery = engine.discover(repo);
        var kinds = discovery.components().stream()
                .collect(Collectors.toMap(RepositoryComponent::appRoot, RepositoryComponent::kind));
        assertEquals(Map.of(".", AGGREGATOR, "api", APPLICATION, "worker", WORKER,
                "tests", TEST, "common", LIBRARY, "unknown", UNKNOWN), kinds);
        assertEquals(2, discovery.services().size());
        discovery.components().forEach(c -> {
            assertFalse(c.reason().isBlank());
            assertFalse(c.signals().isEmpty(), c.appRoot());
            assertTrue(c.confidence() >= 0 && c.confidence() <= 100);
        });
    }

    @Test
    void singleAppModeOnlyNominatesTheTwoServicesDeclaredByCompose() throws IOException {
        var outcome = engine.analyze(repo, snapshot, null);
        assertEquals("AMBIGUOUS_PROJECT", outcome.errorCode());
        var roots = outcome.candidates().stream().map(CandidateApplication::appRoot).collect(Collectors.toSet());
        var declared = new HashSet<String>();
        services(repo).fieldNames().forEachRemaining(declared::add);
        assertEquals(Set.of("api", "worker"), declared);
        assertEquals(declared, roots);
        for (String root : Set.of(".", "common", "tests")) {
            var selected = engine.analyze(repo, snapshot, root);
            assertEquals("UNSUPPORTED_STACK", selected.errorCode(), root);
            assertNull(selected.result());
        }
    }

    @Test
    void pomAloneIsInsufficientEvidence() {
        var outcome = engine.analyze(repo, snapshot, "unknown");
        assertEquals("UNSUPPORTED_STACK", outcome.errorCode());
    }

    @Test
    void mavenReactorIsSufficientEvidenceEvenWithoutCompose() throws IOException {
        Files.delete(repo.resolve("docker-compose.yml"));
        var discovery = engine.discover(repo);
        for (String key : Set.of("api", "worker")) {
            var result = discovery.select(snapshot, key);
            assertTrue(result.success(), result.errorMessage());
            assertEquals(".", result.result().buildPlan().buildContext());
            assertEquals(java.util.List.of("common"), discovery.layout(key).sourceModules());
            assertTrue(discovery.layout(key).buildDependsOn().isEmpty());
        }
    }

    @Test
    void aSharedDependencyAloneDoesNotAuthorizeSendingTheRepository() throws IOException {
        Files.delete(repo.resolve("docker-compose.yml"));
        Files.writeString(repo.resolve("api/Dockerfile"), "FROM alpine\nRUN echo mvn -pl api -am package\nCOPY target/app.jar .");
        assertEquals("BUILD_CONTEXT_AMBIGUOUS", engine.analyze(repo, snapshot, "api").errorCode());
    }

    @Test
    void missingDeclaredModuleBlocksReactorBuild() throws IOException {
        Files.delete(repo.resolve("common/pom.xml"));
        assertEquals("MAVEN_MODULE_MISSING", engine.analyze(repo, snapshot, "api").errorCode());
    }

    @Test
    void composeCannotExcludeRequiredSourceModules() throws IOException {
        Files.writeString(repo.resolve("docker-compose.yml"), "services:\n  api:\n    build: ./api");
        assertEquals("BUILD_CONTEXT_INCOMPLETE", engine.analyze(repo, snapshot, "api").errorCode());
    }

    @Test
    void bothDockerfilesUseTheSharedMavenContext() throws IOException {
        var services = services(repo);
        for (String key : Set.of("api", "worker")) {
            var plan = engine.analyze(repo, snapshot, key).result().buildPlan();
            var build = services.path(key).path("build");
            assertEquals(key + "/Dockerfile", plan.dockerfilePath());
            assertEquals(build.path("dockerfile").asText(), plan.dockerfilePath());
            assertEquals(".", build.path("context").asText());
            assertEquals(key, plan.appRoot());
            assertEquals(".", plan.buildContext());
            assertTrue(Files.isRegularFile(repo.resolve("common/pom.xml")));
            assertTrue(Files.exists(repo.resolve(plan.buildContext()).resolve("common/pom.xml")));
        }
    }

    static JsonNode services(Path root) throws IOException {
        try (var stream = Files.newInputStream(root.resolve("docker-compose.yml"))) {
            var yaml = new Yaml(new SafeConstructor(new LoaderOptions()));
            JsonNode compose = new ObjectMapper().valueToTree(yaml.load(stream));
            return compose.required("services");
        }
    }
}
