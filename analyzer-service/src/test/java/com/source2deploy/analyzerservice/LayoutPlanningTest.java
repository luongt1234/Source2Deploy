package com.source2deploy.analyzerservice;

import com.source2deploy.analyzerservice.domain.detector.ProjectAnalysisEngine;
import com.source2deploy.analyzerservice.domain.model.BuildSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class LayoutPlanningTest {
    @TempDir Path root;
    final ProjectAnalysisEngine engine = new ProjectAnalysisEngine();
    final UUID snapshot = UUID.randomUUID();

    private void write(String path, String text) throws IOException {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
    }

    private void compose(String build) throws IOException {
        write("compose.yml", "services:\n  api:\n    build: " + build);
    }

    @Test
    void nestedComposeUsesDockerfileRelativeToContext() throws IOException {
        write("deployment/compose.yaml", """
                services:
                  api:
                    build: {context: ../backend, dockerfile: api/Dockerfile.prod}
                """);
        write("backend/api/Dockerfile.prod", "FROM nginx\nEXPOSE 9090");
        write("backend/api/Dockerfile", "FROM nginx\nEXPOSE 80");
        var result = engine.analyze(root, snapshot, "backend/api");
        assertTrue(result.success(), result.errorMessage());
        var plan = result.result().buildPlan();
        assertEquals("backend", plan.buildContext());
        assertEquals("backend/api/Dockerfile.prod", plan.dockerfilePath());
        assertEquals(9090, plan.targetPort());
    }

    @Test
    void customDockerfileCanBeTheOnlyApplicationMarker() throws IOException {
        compose("{context: ./api, dockerfile: prod.dockerfile}");
        write("api/prod.dockerfile", "FROM alpine\nEXPOSE 8181");
        var result = engine.analyze(root, snapshot, null);
        assertTrue(result.success(), result.errorMessage());
        assertEquals("api", result.result().appRoot());
        assertEquals(8181, result.result().port());
    }

    @Test
    void localBuildStaysLocalWithoutEvidenceToWiden() throws IOException {
        write("nested/app/Dockerfile", "FROM alpine\nCOPY . .");
        write("pom.xml", "<project/>");
        assertEquals("nested/app", engine.analyze(root, snapshot, null).result().buildPlan().buildContext());
    }

    @ParameterizedTest
    @ValueSource(strings = {"../outside", "/root", "C:/tmp", "api/../../outside", "https://example.org/repo"})
    void unsafeContextIsRejected(String context) throws IOException {
        write("api/Dockerfile", "FROM nginx");
        compose("'" + context + "'");
        var result = engine.analyze(root, snapshot, "api");
        assertFalse(result.success());
        assertNull(result.result());
    }

    @Test
    void missingDockerfileDoesNotFallBackToAnotherRecipe() throws IOException {
        write("api/Dockerfile", "FROM nginx");
        compose("{context: api, dockerfile: missing}");
        assertEquals("DOCKERFILE_MISSING", engine.analyze(root, snapshot, "api").errorCode());
    }

    @Test
    void dynamicAndMultipleComposeChoicesRequireExplicitResolution() throws IOException {
        write("api/Dockerfile", "FROM nginx");
        compose("'$DIR'");
        assertEquals("BUILD_CONTEXT_AMBIGUOUS", engine.analyze(root, snapshot, "api").errorCode());
        compose("api");
        write("docker-compose.yaml", "services:\n  api:\n    build: {context: ., dockerfile: api/Dockerfile}");
        assertEquals("BUILD_CONTEXT_AMBIGUOUS", engine.analyze(root, snapshot, "api").errorCode());
        var confirmed = engine.discover(root, Map.of("api", new BuildSettings("api", "api/Dockerfile", null, null)));
        assertEquals("api", confirmed.select(snapshot, "api").result().buildPlan().buildContext());
    }

    @Test
    void confirmedPathsCannotEscapeOrReferenceMissingDirectories() throws IOException {
        write("api/Dockerfile", "FROM alpine");
        for (var settings : new BuildSettings[]{
                new BuildSettings("../", "api/Dockerfile", null, null),
                new BuildSettings("api", "../../other", null, null),
                new BuildSettings("missing", "api/Dockerfile", null, null)}) {
            assertFalse(engine.discover(root, Map.of("api", settings)).select(snapshot, "api").success());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"$DIR", "${DIR:-.}"})
    void explicitResolutionOfDynamicContextKeepsDependencies(String dynamic) throws IOException {
        write("api/Dockerfile", "FROM nginx");
        write("compose.yml", """
                services:
                  api: {build: '$DIR', depends_on: [db]}
                  db: {image: postgres}
                """.replace("$DIR", dynamic));
        assertEquals("BUILD_CONTEXT_AMBIGUOUS", engine.analyze(root, snapshot, "api").errorCode());
        var discovery = engine.discover(root, Map.of("api", new BuildSettings("api", "api/Dockerfile", null, null)));
        assertEquals("db", discovery.layout("api").links().getFirst().target());
    }

    @Test
    void composeOverrideWithAnotherBuildNeedsConfirmation() throws IOException {
        write("api/Dockerfile", "FROM nginx");
        compose("api");
        write("compose.override.yml", "services:\n  api:\n    build: {context: ., dockerfile: api/Dockerfile}");
        assertEquals("BUILD_CONTEXT_AMBIGUOUS", engine.analyze(root, snapshot, "api").errorCode());
    }

    @Test
    void duplicateServiceKeyIsInvalidYamlForPlanning() throws IOException {
        write("api/Dockerfile", "FROM nginx");
        write("compose.yml", "services:\n  api: {build: api}\n  api: {build: api}");
        assertEquals("COMPOSE_INVALID", engine.analyze(root, snapshot, null).errorCode());
    }

    @Test
    void composeWithUnsafeYamlTagIsRejected() throws IOException {
        write("api/Dockerfile", "FROM nginx");
        write("compose.yml", "services: !!java.lang.Object {}");
        assertEquals("COMPOSE_INVALID", engine.analyze(root, snapshot, null).errorCode());
    }
}
