package com.source2deploy.analyzerservice;

import com.source2deploy.analyzerservice.domain.detector.*;
import com.source2deploy.analyzerservice.domain.model.RepositoryComponent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.source2deploy.analyzerservice.domain.model.RepositoryComponent.Kind.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ComponentDiscoveryTest {
    @TempDir Path root;
    private final ProjectAnalysisEngine engine = new ProjectAnalysisEngine();
    private final UUID snapshot = UUID.randomUUID();

    @Test
    void discoveryAndRepeatedSelectionUseOneScanAndNeverRunCommands() throws IOException {
        write("web/package.json", """
                {"scripts":{"start":"node server.js","postinstall":"touch SHOULD_NOT_EXIST"}}
                """);
        write("web/server.js", "console.log('hi')");
        write("api/requirements.txt", "fastapi");
        write("api/main.py", "from fastapi import FastAPI\napp = FastAPI()");
        var scanner = spy(new RepositoryScanner());
        var custom = new ProjectAnalysisEngine(scanner,
                List.of(new JavaProjectDetector(), new NodeProjectDetector(), new PythonProjectDetector()),
                new DockerfileInspector());
        var discovery = custom.discover(root);
        assertEquals(List.of("api", "web"), discovery.services().stream().map(RepositoryComponent::appRoot).toList());
        assertEquals("AMBIGUOUS_PROJECT", discovery.select(snapshot, null).errorCode());
        assertEquals("INVALID_APP_ROOT", discovery.select(snapshot, "missing").errorCode());
        assertEquals("Python", discovery.select(snapshot, "api").result().detectedLanguage());
        assertEquals("Node.js", discovery.select(snapshot, "./web/").result().detectedLanguage());
        verify(scanner, times(1)).scan(root);
        assertFalse(Files.exists(root.resolve("web/SHOULD_NOT_EXIST")));
        assertThrows(UnsupportedOperationException.class, () -> discovery.components().clear());
    }

    @Test
    void nonRunnableModulesCannotHijackTheOnlyApplication() throws IOException {
        write("api/docker/Dockerfile", "FROM nginx:alpine\nEXPOSE 80");
        write("client/package.json", "{\"main\":\"index.js\",\"exports\":\"./index.js\"}");
        write("client/index.js", "export const a = 1");
        write("cli/package.json", "{\"bin\":\"cli.js\"}");
        write("cli/cli.js", "console.log('test')");
        write("migrations/V1__users.sql", "CREATE TABLE users(id int);");
        write("qa/pom.xml", "<project/>");
        write("qa/src/test/java/Test.java", "public static void main(String[] a) {}");
        write("sandbox/requirements.txt", "fastapi");
        write("sandbox/tests/test_app.py", "from fastapi import FastAPI\napp = FastAPI()");
        write("utils/build.gradle.kts", "plugins { id(\"java-library\") }");
        write("utils/src/main/java/Utils.java", "class Utils {}");
        var discovery = engine.discover(root);
        var kinds = discovery.components().stream()
                .collect(Collectors.toMap(RepositoryComponent::appRoot, RepositoryComponent::kind));
        assertEquals(Map.of("api", APPLICATION, "client", LIBRARY, "cli", TOOL, "migrations", MIGRATION,
                "qa", TEST, "sandbox", TEST, "utils", LIBRARY), kinds);
        assertEquals("api", discovery.select(snapshot, null).result().appRoot());
        for (var component : discovery.components()) {
            if (!component.deployable()) assertNull(discovery.select(snapshot, component.appRoot()).result());
        }
    }

    @Test
    void conflictingStacksRequireConfirmationEvenWhenOneScoresHigher() throws IOException {
        write("pom.xml", "<project/>");
        write("src/main/java/App.java", "@SpringBootApplication class App {}");
        write("package.json", "{\"scripts\":{\"start\":\"node server.js\"}}");
        var result = engine.discover(root);
        assertTrue(result.services().isEmpty());
        assertTrue(result.components().getFirst().requiresConfirmation());
        var selection = result.select(snapshot, ".");
        assertEquals("AMBIGUOUS_PROJECT", selection.errorCode());
        assertEquals(2, selection.candidates().size());
    }

    @Test
    void sourceAndImportConventionsAreNotExecutableEntrypoints() throws IOException {
        write("js/package.json", "{\"name\":\"js\",\"main\":\"index.js\"}");
        write("js/index.js", "module.exports = {name: 'example'};");
        write("ts/package.json", "{\"name\":\"ts\"}");
        write("ts/src/index.ts", "export const number = 1;");
        write("py/requirements.txt", "fastapi");
        write("py/router.py", "from fastapi import APIRouter\nrouter = APIRouter()");
        write("java/pom.xml", "<project/>");
        write("java/src/main/java/Lib.java", "// public static void main(String[] args) {}\nclass Lib {}");
        var discovery = engine.discover(root);
        assertEquals(4, discovery.components().size());
        assertTrue(discovery.services().isEmpty(), () -> discovery.services().toString());
        assertEquals("UNSUPPORTED_STACK", discovery.select(snapshot, null).errorCode());
    }

    @Test
    void executableNodeMainWithoutStartIsStillRecognized() throws IOException {
        write("package.json", "{\"main\":\"index.js\"}");
        write("index.js", "require('http').createServer().listen(8080);");
        var selected = engine.analyze(root, snapshot, null);
        assertTrue(selected.success());
        assertEquals("node index.js", selected.result().buildPlan().buildConfiguration().runCommand());
    }

    @Test
    void namedPythonApplicationUsesTheActualVariable() throws IOException {
        write("requirements.txt", "fastapi");
        write("main.py", "from fastapi import FastAPI\napi = FastAPI()");
        var outcome = engine.analyze(root, snapshot, null);
        assertTrue(outcome.success());
        assertTrue(outcome.result().buildPlan().buildConfiguration().runCommand().contains("main:api"));
    }

    @Test
    void dockerfileInsideTestFixtureIsNeverAutoSelected() throws IOException {
        write("src/test/resources/example/Dockerfile", "FROM nginx:alpine");
        var discovery = engine.discover(root);
        assertTrue(discovery.services().isEmpty());
        assertNull(discovery.select(snapshot, null).result());
    }

    @Test
    void independentNestedProjectsHaveSeparateEvidence() throws IOException {
        write("pom.xml", "<project><packaging>pom</packaging><modules><module>app</module></modules></project>");
        write("app/pom.xml", "<project/>");
        write("app/src/main/java/Main.java", "public static void main(String[] args) {}");
        var discovery = engine.discover(root);
        var parent = discovery.components().getFirst();
        assertEquals(AGGREGATOR, parent.kind());
        assertTrue(parent.signals().stream().noneMatch(s -> s.evidencePath().startsWith("app/")));
        assertEquals("app", discovery.select(snapshot, null).result().appRoot());
    }

    @Test
    void moduleWithTestsAndProductionLibraryDoesNotUseTheTestEntrypoint() throws IOException {
        write("pom.xml", "<project/>");
        write("src/test/java/Fixture.java", "@SpringBootApplication class Fixture {}");
        write("src/main/java/Util.java", "class Util {}");
        var component = engine.discover(root).components().getFirst();
        assertEquals(LIBRARY, component.kind());
        assertFalse(component.deployable());
    }

    @Test
    void packagingAloneCannotReplaceAnEntrypoint() throws IOException {
        write("pom.xml", """
                <project><build><plugins><plugin>
                  <artifactId>spring-boot-maven-plugin</artifactId>
                </plugin></plugins></build></project>
                """);
        write("src/main/java/Utils.java", "class Utils {}");
        var component = engine.discover(root).components().getFirst();
        assertEquals(UNKNOWN, component.kind());
        assertFalse(component.deployable());
        assertTrue(component.signals().stream().anyMatch(s -> s.name().equals("java_packaging_plugin")));
    }

    @Test
    void libraryAndRuntimeInstructionsNeedReview() throws IOException {
        write("build.gradle", "plugins { id 'java-library' }");
        write("src/main/java/Utils.java", "class Utils {}");
        write("Dockerfile", "FROM alpine\nCMD [\"run\"]");
        var discovery = engine.discover(root);
        assertTrue(discovery.components().getFirst().requiresConfirmation());
        assertEquals("AMBIGUOUS_PROJECT", discovery.select(snapshot, null).errorCode());
        assertTrue(discovery.services().isEmpty());
    }

    @Test
    void embeddedMigrationsAndTestSourcesDoNotBecomeServices() throws IOException {
        write("pom.xml", "<project/>");
        write("src/main/java/App.java", "public static void main(String[] args) {}");
        write("src/main/resources/db/migration/V1__init.sql", "SELECT 1");
        write("src/test/java/Fake.java", "@SpringBootApplication class Fake {}");
        var discovery = engine.discover(root);
        assertEquals(1, discovery.components().size());
        assertEquals(APPLICATION, discovery.services().getFirst().kind());
        assertTrue(discovery.services().getFirst().signals().stream()
                .anyMatch(s -> s.evidencePath().equals("src/main/java/App.java")));
    }

    @Test
    void emptyRepositoryHasNoComponentsOrPlans() {
        var discovery = engine.discover(root);
        assertTrue(discovery.components().isEmpty());
        assertEquals("EMPTY_REPOSITORY", discovery.select(snapshot, null).errorCode());
    }

    private void write(String name, String contents) throws IOException {
        Path target = root.resolve(name);
        Files.createDirectories(target.getParent());
        Files.writeString(target, contents);
    }
}
