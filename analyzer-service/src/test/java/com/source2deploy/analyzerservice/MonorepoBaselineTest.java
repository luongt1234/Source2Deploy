package com.source2deploy.analyzerservice;

import com.source2deploy.analyzerservice.domain.detector.ProjectAnalysisEngine;
import com.source2deploy.analyzerservice.domain.model.BuildPlan;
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
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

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
    void singleAppModeAlsoNominatesLibraryAndTestModule() throws IOException {
        var outcome = engine.analyze(repo, snapshot, null);
        assertEquals("AMBIGUOUS_PROJECT", outcome.errorCode());
        var roots = outcome.candidates().stream().map(CandidateApplication::appRoot).collect(Collectors.toSet());
        var declared = new HashSet<String>();
        services(repo).fieldNames().forEachRemaining(declared::add);
        assertEquals(Set.of("api", "worker"), declared);
        assertEquals(Set.of("api", "worker", "common", "tests"), roots);
        assertEquals(BuildPlan.Mode.GENERATED_CONFIG,
                engine.analyze(repo, snapshot, "common").result().buildPlan().mode());
    }

    @Test
    void pomAloneIsInsufficientEvidence() {
        var outcome = engine.analyze(repo, snapshot, "unknown");
        assertEquals("UNSUPPORTED_STACK", outcome.errorCode());
    }

    @Test
    void singleAppContextOmitsTheCommonModuleNeededByBothImages() throws IOException {
        var services = services(repo);
        for (String key : Set.of("api", "worker")) {
            var plan = engine.analyze(repo, snapshot, key).result().buildPlan();
            var build = services.path(key).path("build");
            assertEquals(key + "/Dockerfile", plan.dockerfilePath());
            assertEquals(build.path("dockerfile").asText(), plan.dockerfilePath());
            assertEquals(".", build.path("context").asText());
            assertEquals(key, plan.buildContext());
            assertTrue(Files.isRegularFile(repo.resolve("common/pom.xml")));
            assertFalse(Files.exists(repo.resolve(plan.buildContext()).resolve("common/pom.xml")));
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
