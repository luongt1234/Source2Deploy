package com.source2deploy.analyzerservice;

import com.source2deploy.analyzerservice.domain.detector.ProjectAnalysisEngine;
import com.source2deploy.analyzerservice.domain.model.BuildPlan;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ProjectAnalysisEngineTest {

    private final ProjectAnalysisEngine engine = new ProjectAnalysisEngine();

    @Test
    void shouldDetectMavenSpringBootJava21WithCustomPort(@TempDir Path dir) throws IOException {
        writeFile(dir, "pom.xml", """
                <project>
                  <properties><java.version>21</java.version></properties>
                  <dependencies>
                    <dependency><artifactId>spring-boot-starter-web</artifactId></dependency>
                  </dependencies>
                </project>
                """);
        writeFile(dir, "src/main/java/com/example/App.java", """
                package com.example;
                @SpringBootApplication
                public class App { public static void main(String[] args) {} }
                """);
        writeFile(dir, "src/main/resources/application.yml", """
                server:
                  port: 9090
                """);

        UUID snapshotId = UUID.randomUUID();
        ProjectAnalysisEngine.AnalysisOutcome outcome = engine.analyze(dir, snapshotId, null);

        assertTrue(outcome.success());
        assertEquals("Java", outcome.result().detectedLanguage());
        assertEquals("Spring Boot", outcome.result().detectedFramework());
        assertEquals("21", outcome.result().runtimeVersion());
        assertEquals("maven", outcome.result().buildTool());
        assertEquals(9090, outcome.result().port());
        assertEquals(100, outcome.result().confidenceScore());
        assertEquals(BuildPlan.Mode.GENERATED_CONFIG, outcome.result().buildPlan().mode());
        assertEquals(".", outcome.result().buildPlan().appRoot());
        assertEquals(".", outcome.result().buildPlan().buildContext());
        assertEquals(snapshotId, outcome.result().buildPlan().sourceSnapshotId());
        assertNotNull(outcome.result().buildPlan().buildConfiguration());
        assertEquals(9090, outcome.result().buildPlan().targetPort());
    }

    @Test
    void shouldDetectGradleWithDockerSubdirDockerfileAndExposePort(@TempDir Path dir) throws IOException {
        writeFile(dir, "build.gradle.kts", """
                plugins { id("org.springframework.boot") version "3.3.5" }
                java { toolchain { languageVersion.set(JavaLanguageVersion.of(17)) } }
                """);
        writeFile(dir, "src/main/java/App.java", "@SpringBootApplication public class App {}");
        writeFile(dir, "docker/Dockerfile", """
                FROM gradle:8-jdk17 AS build
                EXPOSE 9999
                FROM eclipse-temurin:17-jre-alpine
                EXPOSE 8085/tcp
                """);

        UUID snapshotId = UUID.randomUUID();
        ProjectAnalysisEngine.AnalysisOutcome outcome = engine.analyze(dir, snapshotId, null);

        assertTrue(outcome.success());
        assertEquals("Java", outcome.result().detectedLanguage());
        assertEquals("gradle", outcome.result().buildTool());
        assertEquals("17", outcome.result().runtimeVersion());
        assertEquals(8085, outcome.result().port());
        assertEquals("docker/Dockerfile", outcome.result().dockerfilePath());
        assertEquals(BuildPlan.Mode.EXISTING_DOCKERFILE, outcome.result().buildPlan().mode());
        assertEquals("docker/Dockerfile", outcome.result().buildPlan().dockerfilePath());
    }

    @Test
    void shouldDetectNextJsWithPnpmAndNode20(@TempDir Path dir) throws IOException {
        writeFile(dir, "package.json", """
                {
                  "name": "web-app",
                  "scripts": { "build": "next build", "start": "next start" },
                  "dependencies": { "next": "15.0.0", "react": "19.0.0" }
                }
                """);
        writeFile(dir, "pnpm-lock.yaml", "lockfileVersion: '9.0'");
        writeFile(dir, ".nvmrc", "20.11.0\n");
        writeFile(dir, "next.config.mjs", "export default {};");
        writeFile(dir, "app/page.tsx", "export default function Home() { return null; }");

        ProjectAnalysisEngine.AnalysisOutcome outcome = engine.analyze(dir, UUID.randomUUID(), null);

        assertTrue(outcome.success());
        assertEquals("Node.js", outcome.result().detectedLanguage());
        assertEquals("Next.js", outcome.result().detectedFramework());
        assertEquals("20", outcome.result().runtimeVersion());
        assertEquals("pnpm", outcome.result().buildTool());
        assertEquals(3000, outcome.result().port());
        assertEquals(BuildPlan.Mode.GENERATED_CONFIG, outcome.result().buildPlan().mode());
        assertTrue(outcome.result().buildPlan().buildConfiguration().buildCommand().contains("pnpm"));
    }

    @Test
    void shouldDetectFastApiPythonApp(@TempDir Path dir) throws IOException {
        writeFile(dir, "requirements.txt", "fastapi==0.115.0\nuvicorn==0.32.0\n");
        writeFile(dir, "app/main.py", """
                from fastapi import FastAPI
                app = FastAPI()
                """);

        ProjectAnalysisEngine.AnalysisOutcome outcome = engine.analyze(dir, UUID.randomUUID(), null);

        assertTrue(outcome.success());
        assertEquals("Python", outcome.result().detectedLanguage());
        assertEquals("FastAPI", outcome.result().detectedFramework());
        assertEquals("pip", outcome.result().buildTool());
        assertEquals(8000, outcome.result().port());
        assertEquals(BuildPlan.Mode.GENERATED_CONFIG, outcome.result().buildPlan().mode());
        assertTrue(outcome.result().buildPlan().buildConfiguration().runCommand().contains("uvicorn app.main:app"));
    }

    @Test
    void shouldDetectDockerfileOnlyRepository(@TempDir Path dir) throws IOException {
        writeFile(dir, "Dockerfile", "FROM nginx:alpine\nEXPOSE 80\n");

        ProjectAnalysisEngine.AnalysisOutcome outcome = engine.analyze(dir, UUID.randomUUID(), null);

        assertTrue(outcome.success());
        assertEquals("Custom", outcome.result().detectedLanguage());
        assertEquals("Dockerfile", outcome.result().detectedFramework());
        assertEquals(80, outcome.result().port());
        assertEquals(BuildPlan.Mode.EXISTING_DOCKERFILE, outcome.result().buildPlan().mode());
    }

    @Test
    void shouldFailOnEmptyRepository(@TempDir Path dir) {
        ProjectAnalysisEngine.AnalysisOutcome outcome = engine.analyze(dir, UUID.randomUUID(), null);

        assertFalse(outcome.success());
        assertEquals("EMPTY_REPOSITORY", outcome.errorCode());
    }

    @Test
    void shouldReportAmbiguousMonorepoAndResolveWhenAppRootSelected(@TempDir Path dir) throws IOException {
        writeFile(dir, "api/pom.xml", "<project><properties><java.version>21</java.version></properties></project>");
        writeFile(dir, "api/src/main/java/ApiApp.java", "@SpringBootApplication public class ApiApp {}");
        writeFile(dir, "api/docker/Dockerfile", "FROM eclipse-temurin:21-jre-alpine\nEXPOSE 8081\n");

        writeFile(dir, "web/package.json", """
                { "scripts": { "build": "next build", "start": "next start" }, "dependencies": { "next": "15.0.0" } }
                """);
        writeFile(dir, "web/app/page.tsx", "export default function Page() {}");

        UUID snapshotId = UUID.randomUUID();
        ProjectAnalysisEngine.AnalysisOutcome ambiguous = engine.analyze(dir, snapshotId, null);
        assertFalse(ambiguous.success());
        assertEquals("AMBIGUOUS_PROJECT", ambiguous.errorCode());
        assertEquals(2, ambiguous.candidates().size());

        ProjectAnalysisEngine.AnalysisOutcome apiSelected = engine.analyze(dir, snapshotId, "api");
        assertTrue(apiSelected.success());
        assertEquals("api", apiSelected.result().appRoot());
        assertEquals("api", apiSelected.result().buildPlan().buildContext());
        assertEquals("api/docker/Dockerfile", apiSelected.result().buildPlan().dockerfilePath());
        assertEquals(8081, apiSelected.result().port());

        ProjectAnalysisEngine.AnalysisOutcome webSelected = engine.analyze(dir, snapshotId, "web");
        assertTrue(webSelected.success());
        assertEquals("web", webSelected.result().appRoot());
        assertEquals("Node.js", webSelected.result().detectedLanguage());
        assertEquals(BuildPlan.Mode.GENERATED_CONFIG, webSelected.result().buildPlan().mode());
    }

    private void writeFile(Path root, String relative, String content) throws IOException {
        Path target = root.resolve(relative);
        Files.createDirectories(target.getParent());
        Files.writeString(target, content);
    }
}
