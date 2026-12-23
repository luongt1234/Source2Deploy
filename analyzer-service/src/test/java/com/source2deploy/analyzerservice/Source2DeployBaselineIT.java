package com.source2deploy.analyzerservice;

import com.source2deploy.analyzerservice.domain.detector.ProjectAnalysisEngine;
import com.source2deploy.analyzerservice.domain.model.CandidateApplication;
import com.source2deploy.analyzerservice.domain.model.RepositoryComponent;
import org.junit.jupiter.api.Test;

import javax.xml.parsers.DocumentBuilderFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/** Run explicitly against a clean export of ba92ab6. See docs/microservices-support/baseline.md. */
class Source2DeployBaselineIT {
    private static final Set<String> SERVICES = Set.of(
            "analyzer-service", "auth-service", "build-service", "deploy-service", "deployment-service",
            "gateway-service", "infrastructure-service", "monitoring-service", "project-service", "source-service");
    private static final Set<String> LIBRARIES = Set.of(
            "shared/event-contracts", "shared/resource-security", "shared/service-base");

    private final Path repo = Path.of(System.getProperty("s2d.baselineRoot", "..")).toAbsolutePath().normalize();

    @Test
    void mavenAndComposeAgreeOnTenServicesAndThreeLibraries() throws Exception {
        var factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var pom = factory.newDocumentBuilder().parse(repo.resolve("pom.xml").toFile());
        var modules = pom.getElementsByTagName("module");
        var names = new HashSet<String>();
        for (int i = 0; i < modules.getLength(); i++) {
            names.add(modules.item(i).getTextContent().trim());
        }
        assertEquals(allModules(), names);

        var built = new HashSet<String>();
        var services = MonorepoBaselineTest.services(repo);
        services.fields().forEachRemaining(entry -> {
            var build = entry.getValue().get("build");
            if (build == null) return;
            String key = entry.getKey();
            built.add(key);
            assertEquals(".", build.path("context").asText(), key);
            assertEquals(key + "/Dockerfile", build.path("dockerfile").asText());
            assertTrue(Files.isRegularFile(repo.resolve(key).resolve("Dockerfile")), key);
        });
        assertEquals(SERVICES, built);
        var ignores = Files.readAllLines(repo.resolve(".dockerignore"));
        assertTrue(ignores.containsAll(Set.of(".git", "**/target", "**/.env", "**/*.key", "**/*.pem")));
    }

    @Test
    void discoverySeparatesTenDeployablesThreeLibrariesAndTheParent() {
        var discovery = new ProjectAnalysisEngine().discover(repo);
        assertEquals(14, discovery.components().size());
        assertEquals(SERVICES, discovery.services().stream()
                .map(RepositoryComponent::appRoot).collect(Collectors.toSet()));
        assertEquals(LIBRARIES, discovery.components().stream()
                .filter(c -> c.kind() == RepositoryComponent.Kind.LIBRARY)
                .map(RepositoryComponent::appRoot).collect(Collectors.toSet()));
        var parent = discovery.components().stream().filter(c -> c.appRoot().equals(".")).findFirst().orElseThrow();
        assertEquals(RepositoryComponent.Kind.AGGREGATOR, parent.kind());
    }

    @Test
    void singleAppModeExcludesSharedLibrariesButStillNeedsRootContext() {
        var engine = new ProjectAnalysisEngine();
        var snapshot = UUID.randomUUID();
        var outcome = engine.analyze(repo, snapshot, null);
        assertEquals("AMBIGUOUS_PROJECT", outcome.errorCode());
        assertEquals(SERVICES, outcome.candidates().stream()
                .map(CandidateApplication::appRoot).collect(Collectors.toSet()));

        var selected = engine.analyze(repo, snapshot, "build-service");
        assertTrue(selected.success(), selected.errorMessage());
        var plan = selected.result().buildPlan();
        assertEquals("build-service/Dockerfile", plan.dockerfilePath());
        assertEquals("build-service", plan.buildContext());
        assertEquals(8084, plan.targetPort());
        assertFalse(Files.exists(repo.resolve(plan.buildContext()).resolve("shared/service-base/pom.xml")));
    }

    private static Set<String> allModules() {
        var result = new HashSet<>(SERVICES);
        result.addAll(LIBRARIES);
        return result;
    }
}
