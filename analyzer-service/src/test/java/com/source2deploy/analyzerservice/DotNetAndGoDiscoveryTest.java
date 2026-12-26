package com.source2deploy.analyzerservice;

import com.source2deploy.analyzerservice.application.service.ManifestPlanner;
import com.source2deploy.analyzerservice.domain.detector.ProjectAnalysisEngine;
import com.source2deploy.analyzerservice.domain.model.BuildPlan;
import com.source2deploy.analyzerservice.domain.model.RepositoryComponent;
import com.source2deploy.event.analysis.BuildPlanMode;
import com.source2deploy.event.manifest.ManifestAnalysisRef;
import com.source2deploy.event.manifest.ManifestAnalysisRequestedEvent;
import com.source2deploy.event.manifest.ManifestSource;
import com.source2deploy.event.manifest.ServiceDefinition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class DotNetAndGoDiscoveryTest {

    private final ProjectAnalysisEngine engine = new ProjectAnalysisEngine();
    private final ManifestPlanner planner = new ManifestPlanner();

    @Test
    void detectsFiveDotNetWebProjectsLibraryAndTestWithoutDockerfiles(@TempDir Path dir) throws IOException {
        write(dir, "Suite.sln", "Microsoft Visual Studio Solution File, Format Version 12.00\n");
        for (int i = 1; i <= 5; i++) {
            String name = "Web" + i;
            write(dir, name + "/" + name + ".csproj", """
                    <Project Sdk="Microsoft.NET.Sdk.Web">
                      <PropertyGroup>
                        <TargetFramework>net8.0</TargetFramework>
                      </PropertyGroup>
                    </Project>
                    """);
            write(dir, name + "/Program.cs", """
                    var builder = WebApplication.CreateBuilder(args);
                    var app = builder.Build();
                    app.MapGet("/", () => "ok");
                    app.Run();
                    """);
            write(dir, name + "/appsettings.json", """
                    { "Urls": "http://0.0.0.0:500%d" }
                    """.formatted(i));
        }
        write(dir, "Shared/Shared.csproj", """
                <Project Sdk="Microsoft.NET.Sdk">
                  <PropertyGroup>
                    <TargetFramework>net8.0</TargetFramework>
                  </PropertyGroup>
                </Project>
                """);
        write(dir, "Shared/Model.cs", "namespace Shared; public record Item(int Id);");

        // Test project even with OutputType=Exe must remain TEST, never APPLICATION
        write(dir, "Suite.Tests/Suite.Tests.csproj", """
                <Project Sdk="Microsoft.NET.Sdk">
                  <PropertyGroup>
                    <TargetFramework>net8.0</TargetFramework>
                    <OutputType>Exe</OutputType>
                    <IsTestProject>true</IsTestProject>
                  </PropertyGroup>
                  <ItemGroup>
                    <PackageReference Include="Microsoft.NET.Test.Sdk" Version="17.11.0" />
                    <PackageReference Include="xunit" Version="2.9.0" />
                  </ItemGroup>
                </Project>
                """);
        write(dir, "Suite.Tests/Program.cs", "public class TestRunner { public static void Main() {} }");

        var discovery = engine.discover(dir);
        Map<String, RepositoryComponent.Kind> kinds = discovery.components().stream()
                .collect(Collectors.toMap(RepositoryComponent::appRoot, RepositoryComponent::kind));

        assertEquals(RepositoryComponent.Kind.AGGREGATOR, kinds.get("."));
        assertEquals(RepositoryComponent.Kind.LIBRARY, kinds.get("Shared"));
        assertEquals(RepositoryComponent.Kind.TEST, kinds.get("Suite.Tests"));
        for (int i = 1; i <= 5; i++) {
            assertEquals(RepositoryComponent.Kind.APPLICATION, kinds.get("Web" + i));
        }
        assertEquals(5, discovery.services().size());

        // Single-app mode must report AMBIGUOUS_PROJECT with 5 candidates and reject library/test
        UUID snapshotId = UUID.randomUUID();
        var ambiguous = discovery.select(snapshotId, null);
        assertFalse(ambiguous.success());
        assertEquals("AMBIGUOUS_PROJECT", ambiguous.errorCode());
        assertEquals(5, ambiguous.candidates().size());

        var selectedLib = discovery.select(snapshotId, "Shared");
        assertFalse(selectedLib.success());
        assertEquals("UNSUPPORTED_STACK", selectedLib.errorCode());

        var selectedTest = discovery.select(snapshotId, "Suite.Tests");
        assertFalse(selectedTest.success());
        assertEquals("UNSUPPORTED_STACK", selectedTest.errorCode());

        var selectedWeb = discovery.select(snapshotId, "Web3");
        assertTrue(selectedWeb.success());
        assertEquals(".NET", selectedWeb.result().detectedLanguage());
        assertEquals("ASP.NET Core", selectedWeb.result().detectedFramework());
        assertEquals("8.0", selectedWeb.result().runtimeVersion());
        assertEquals("dotnet", selectedWeb.result().buildTool());
        assertEquals(5003, selectedWeb.result().port());
        assertEquals(BuildPlan.Mode.GENERATED_CONFIG, selectedWeb.result().buildPlan().mode());

        // Manifest proposal yields 5 Web services
        var proposal = planner.propose(request(snapshotId), 1, discovery);
        assertEquals(5, proposal.draft().services().size());
        assertTrue(proposal.draft().services().stream()
                .allMatch(s -> s.buildPlan().mode() == BuildPlanMode.GENERATED_CONFIG));
    }

    @Test
    void detectsDotNetSolutionWithDockerfilesWorkerAndProjectReferences(@TempDir Path dir) throws IOException {
        write(dir, "Enterprise.sln", "Microsoft Visual Studio Solution File, Format Version 12.00\n");
        write(dir, "Shared/Shared.csproj", """
                <Project Sdk="Microsoft.NET.Sdk">
                  <PropertyGroup><TargetFramework>net9.0</TargetFramework></PropertyGroup>
                </Project>
                """);
        write(dir, "Shared/Dto.cs", "namespace Shared; public record Event(string Name);");

        var compose = new StringBuilder("services:\n");
        for (int i = 1; i <= 5; i++) {
            String name = "Web" + i;
            write(dir, name + "/" + name + ".csproj", """
                    <Project Sdk="Microsoft.NET.Sdk.Web">
                      <PropertyGroup><TargetFramework>net9.0</TargetFramework></PropertyGroup>
                      <ItemGroup><ProjectReference Include="..\\Shared\\Shared.csproj" /></ItemGroup>
                    </Project>
                    """);
            write(dir, name + "/Program.cs", "var b = WebApplication.CreateBuilder(args); b.Build().Run();");
            write(dir, name + "/Dockerfile", "FROM mcr.microsoft.com/dotnet/aspnet:9.0\nEXPOSE 8080\n");
            compose.append("  ").append(name.toLowerCase()).append(":\n")
                    .append("    build: { context: ., dockerfile: ").append(name).append("/Dockerfile }\n");
        }
        write(dir, "Jobs/Jobs.csproj", """
                <Project Sdk="Microsoft.NET.Sdk.Worker">
                  <PropertyGroup><TargetFramework>net9.0</TargetFramework></PropertyGroup>
                  <ItemGroup><ProjectReference Include="..\\Shared\\Shared.csproj" /></ItemGroup>
                </Project>
                """);
        write(dir, "Jobs/Program.cs", "var host = Host.CreateApplicationBuilder(args).Build(); host.Run();");
        write(dir, "Jobs/Dockerfile", "FROM mcr.microsoft.com/dotnet/runtime:9.0\n");
        compose.append("  jobs:\n    build: { context: ., dockerfile: Jobs/Dockerfile }\n");

        write(dir, "Tests/Tests.csproj", """
                <Project Sdk="Microsoft.NET.Sdk">
                  <PropertyGroup><TargetFramework>net9.0</TargetFramework></PropertyGroup>
                  <ItemGroup><PackageReference Include="NUnit" Version="4.2.0" /></ItemGroup>
                </Project>
                """);
        write(dir, "Tests/UnitTest.cs", "public class UnitTest {}");
        write(dir, "compose.yml", compose.toString());

        UUID snapshotId = UUID.randomUUID();
        var discovery = engine.discover(dir);
        var proposal = planner.propose(request(snapshotId), 1, discovery);

        assertEquals(6, proposal.draft().services().size());
        Map<String, ServiceDefinition> byKey = proposal.draft().services().stream()
                .collect(Collectors.toMap(ServiceDefinition::serviceKey, s -> s));
        assertEquals(ServiceDefinition.Kind.WORKER, byKey.get("jobs").kind());
        for (String key : List.of("web1", "web2", "web3", "web4", "web5", "jobs")) {
            assertEquals(BuildPlanMode.EXISTING_DOCKERFILE, byKey.get(key).buildPlan().mode());
            assertEquals(".", byKey.get(key).buildPlan().buildContext());
            assertEquals(List.of("Shared"), byKey.get(key).sourceModules());
        }
    }

    @Test
    void rejectsDotNetGeneratedRecipeWhenReferencingSiblingProjectWithoutDockerfile(@TempDir Path dir) throws IOException {
        write(dir, "Shared/Shared.csproj", "<Project Sdk=\"Microsoft.NET.Sdk\"><PropertyGroup><TargetFramework>net8.0</TargetFramework></PropertyGroup></Project>");
        write(dir, "Shared/Lib.cs", "namespace Shared; public class Lib {}");
        write(dir, "Api/Api.csproj", """
                <Project Sdk="Microsoft.NET.Sdk.Web">
                  <PropertyGroup><TargetFramework>net8.0</TargetFramework></PropertyGroup>
                  <ItemGroup><ProjectReference Include="../Shared/Shared.csproj" /></ItemGroup>
                </Project>
                """);
        write(dir, "Api/Program.cs", "var app = WebApplication.CreateBuilder(args).Build(); app.Run();");

        var discovery = engine.discover(dir);
        assertEquals(1, discovery.services().size());
        var outcome = discovery.select(UUID.randomUUID(), "Api");
        assertFalse(outcome.success());
        assertEquals("BUILD_CONTEXT_INCOMPLETE", outcome.errorCode());
    }

    @Test
    void distinguishesGoExecutablesFromLibraryPackagesAndTests(@TempDir Path dir) throws IOException {
        write(dir, "go.work", "go 1.23\n\nuse (\n\t./services/api\n\t./services/worker\n\t./pkg/shared\n\t./pkg/onlytests\n)\n");

        write(dir, "services/api/go.mod", "module example.com/api\n\ngo 1.23.1\n\nrequire github.com/gin-gonic/gin v1.10.0\n");
        write(dir, "services/api/main.go", """
                package main
                import "github.com/gin-gonic/gin"
                func main() {
                    r := gin.Default()
                    r.Run(":8081")
                }
                """);

        write(dir, "services/worker/go.mod", "module example.com/worker\n\ngo 1.23\n");
        write(dir, "services/worker/main.go", "package main\nfunc main() {}\n");

        write(dir, "pkg/shared/go.mod", "module example.com/shared\n\ngo 1.23\n");
        write(dir, "pkg/shared/util.go", "package shared\n// func main() {} in a comment must not trigger executable\nfunc Add(a, b int) int { return a + b }\n");
        write(dir, "pkg/shared/util_test.go", "package shared\nimport \"testing\"\nfunc TestAdd(t *testing.T) {}\n");

        write(dir, "pkg/onlytests/go.mod", "module example.com/onlytests\n\ngo 1.23\n");
        write(dir, "pkg/onlytests/suite_test.go", "package onlytests\nimport \"testing\"\nfunc TestSuite(t *testing.T) {}\n");

        var discovery = engine.discover(dir);
        Map<String, RepositoryComponent.Kind> kinds = discovery.components().stream()
                .collect(Collectors.toMap(RepositoryComponent::appRoot, RepositoryComponent::kind));

        assertEquals(RepositoryComponent.Kind.AGGREGATOR, kinds.get("."));
        assertEquals(RepositoryComponent.Kind.APPLICATION, kinds.get("services/api"));
        assertEquals(RepositoryComponent.Kind.WORKER, kinds.get("services/worker"));
        assertEquals(RepositoryComponent.Kind.LIBRARY, kinds.get("pkg/shared"));
        assertEquals(RepositoryComponent.Kind.TEST, kinds.get("pkg/onlytests"));
        assertEquals(2, discovery.services().size());

        UUID snapshotId = UUID.randomUUID();
        var api = discovery.select(snapshotId, "services/api");
        assertTrue(api.success());
        assertEquals("Go", api.result().detectedLanguage());
        assertEquals("Gin", api.result().detectedFramework());
        assertEquals("1.23", api.result().runtimeVersion());
        assertEquals("go", api.result().buildTool());
        assertEquals(8081, api.result().port());
        assertEquals(BuildPlan.Mode.GENERATED_CONFIG, api.result().buildPlan().mode());

        assertFalse(discovery.select(snapshotId, "pkg/shared").success());
        assertEquals("UNSUPPORTED_STACK", discovery.select(snapshotId, "pkg/shared").errorCode());

        var proposal = planner.propose(request(snapshotId), 1, discovery);
        assertEquals(2, proposal.draft().services().size());
    }

    @Test
    void detectsSingleModuleGoMonorepoWithCmdExecutablesAndDockerfiles(@TempDir Path dir) throws IOException {
        write(dir, "go.mod", "module example.com/monorepo\n\ngo 1.22\n");
        write(dir, "pkg/math/math.go", "package math\nfunc Sum(a, b int) int { return a + b }\n");
        write(dir, "cmd/api/main.go", "package main\nimport \"net/http\"\nfunc main() { http.ListenAndServe(\":9090\", nil) }\n");
        write(dir, "cmd/api/Dockerfile", "FROM golang:1.22-alpine\nEXPOSE 9090\n");
        write(dir, "cmd/worker/main.go", "package main\nfunc main() {}\n");
        write(dir, "cmd/worker/Dockerfile", "FROM golang:1.22-alpine\n");
        write(dir, "compose.yml", """
                services:
                  api:
                    build: { context: ., dockerfile: cmd/api/Dockerfile }
                  worker:
                    build: { context: ., dockerfile: cmd/worker/Dockerfile }
                """);

        UUID snapshotId = UUID.randomUUID();
        var discovery = engine.discover(dir);
        Map<String, RepositoryComponent.Kind> kinds = discovery.components().stream()
                .collect(Collectors.toMap(RepositoryComponent::appRoot, RepositoryComponent::kind));

        assertEquals(RepositoryComponent.Kind.LIBRARY, kinds.get("."));
        assertEquals(RepositoryComponent.Kind.APPLICATION, kinds.get("cmd/api"));
        assertEquals(RepositoryComponent.Kind.WORKER, kinds.get("cmd/worker"));

        var proposal = planner.propose(request(snapshotId), 1, discovery);
        assertEquals(2, proposal.draft().services().size());
        for (var service : proposal.draft().services()) {
            assertEquals(".", service.buildPlan().buildContext());
            assertEquals(BuildPlanMode.EXISTING_DOCKERFILE, service.buildPlan().mode());
        }
    }

    @Test
    void rejectsGoLibraryOnlyRepositoryInSingleAppMode(@TempDir Path dir) throws IOException {
        write(dir, "go.mod", "module example.com/libonly\n\ngo 1.22\n");
        write(dir, "lib.go", "package libonly\nfunc Hello() string { return \"hi\" }\n");

        var outcome = engine.analyze(dir, UUID.randomUUID(), null);
        assertFalse(outcome.success());
        assertEquals("UNSUPPORTED_STACK", outcome.errorCode());
    }

    private static ManifestAnalysisRequestedEvent request(UUID snapshotId) {
        UUID projectId = UUID.randomUUID();
        var source = new ManifestSource(projectId, snapshotId, "a".repeat(40), "b".repeat(64), 1024L);
        var ref = new ManifestAnalysisRef(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        return new ManifestAnalysisRequestedEvent(ref, source, "s3://snapshots/test.tar.gz", Instant.now());
    }

    private static void write(Path root, String rel, String content) throws IOException {
        Path path = root.resolve(rel);
        Files.createDirectories(path.getParent());
        Files.writeString(path, content);
    }
}
