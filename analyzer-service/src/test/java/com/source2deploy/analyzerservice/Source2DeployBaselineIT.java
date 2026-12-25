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

/** Run explicitly against a clean export of ba92ab6. See docs/microservices-support/00-baseline.md. */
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
    void allTenBuildPlansMatchCompose() throws Exception {
        var discovery = new ProjectAnalysisEngine().discover(repo);
        var services = MonorepoBaselineTest.services(repo);
        var snapshot = UUID.randomUUID();
        for (String name : SERVICES) {
            var selected = discovery.select(snapshot, name);
            assertTrue(selected.success(), () -> name + ": " + selected.errorMessage());
            var plan = selected.result().buildPlan();
            assertEquals(name, plan.appRoot());
            var build = services.required(name).required("build");
            assertEquals(build.required("context").asText(), plan.buildContext(), name);
            assertEquals(build.required("dockerfile").asText(), plan.dockerfilePath(), name);
        }
    }

    @Test
    void singleAppModeExcludesSharedLibrariesAndUsesRootContext() {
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
        assertEquals(".", plan.buildContext());
        assertEquals(8084, plan.targetPort());
        assertTrue(Files.exists(repo.resolve(plan.buildContext()).resolve("shared/service-base/pom.xml")));
    }

    @Test
    void draftKeepsSharedInputsAndRuntimeDependenciesSeparate() {
        var draft = ManifestPlanningTest.propose(new ProjectAnalysisEngine().discover(repo)).draft();
        assertEquals(10, draft.services().size());
        assertTrue(draft.services().stream().allMatch(s -> s.buildDependsOn().isEmpty()));
        var build = draft.services().stream().filter(s -> s.serviceKey().equals("build-service")).findFirst().orElseThrow();
        assertEquals(LIBRARIES, Set.copyOf(build.sourceModules()));
        var gateway = draft.services().stream().filter(s -> s.serviceKey().equals("gateway-service")).findFirst().orElseThrow();
        assertTrue(gateway.readyAfter().isEmpty());
        assertTrue(gateway.runtimeLinks().stream().anyMatch(link -> link.requiredStart()
                && link.relation().equals("service_started")));
    }

    private static Set<String> allModules() {
        var result = new HashSet<>(SERVICES);
        result.addAll(LIBRARIES);
        return result;
    }
}
