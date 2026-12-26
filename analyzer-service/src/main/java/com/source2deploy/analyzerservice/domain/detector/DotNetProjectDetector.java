package com.source2deploy.analyzerservice.domain.detector;

import com.source2deploy.analyzerservice.domain.model.AnalysisSignal;
import com.source2deploy.analyzerservice.domain.model.BuildConfiguration;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Signal-based detector for .NET (ASP.NET Core Web, Worker, Console, Library, Test & Solution) projects.
 */
public class DotNetProjectDetector implements ProjectTypeDetector {

    private static final Pattern ENTRY_METHOD = Pattern.compile(
            "(?:WebApplication\\.Create(?:Slim|Empty)?Builder\\s*\\(|WebApplication\\.Create\\s*\\(|Host\\.Create(?:Default|Application)Builder\\s*\\(|WebHost\\.CreateDefaultBuilder\\s*\\(|static\\s+(?:async\\s+)?(?:void|int|Task(?:\\s*<\\s*int\\s*>)?)\\s+Main\\s*\\(|\\[<EntryPoint>\\])");
    private static final Pattern TOP_LEVEL_RUN = Pattern.compile(
            "(?:\\.Run(?:Async)?\\s*\\(|\\.Map(?:Get|Post|Put|Delete|Controllers|GrpcService)\\s*\\()");
    private static final Pattern HTTP_PORT = Pattern.compile("http://[^\"'\\s;]+:(\\d{2,5})");

    @Override
    public String stackName() {
        return ".NET";
    }

    @Override
    public Optional<StackDetection> detect(RepositoryIndex.AppView view) {
        List<AnalysisSignal> signals = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        List<String> projectFiles = view.filesWithExtension(".csproj", ".fsproj", ".vbproj").stream()
                .filter(path -> !view.toAppRelativePath(path).contains("/"))
                .sorted()
                .toList();
        List<String> solutionFiles = view.filesWithExtension(".sln").stream()
                .filter(path -> !view.toAppRelativePath(path).contains("/"))
                .sorted()
                .toList();

        if (projectFiles.isEmpty()) {
            if (!solutionFiles.isEmpty()) {
                signals.add(new AnalysisSignal("MODULE", "dotnet_solution", solutionFiles.getFirst(), 40,
                        "Found .NET solution file grouping child projects"));
                return Optional.of(new StackDetection(view.appRoot(), ".NET", ".NET Solution", "8.0", "dotnet",
                        8080, 40, false, null, signals, warnings));
            }
            return Optional.empty();
        }

        String projectRepoPath = projectFiles.getFirst();
        String projectFileName = view.toAppRelativePath(projectRepoPath);
        if (projectFiles.size() > 1) {
            warnings.add("Multiple .NET project files found in " + view.appRoot() + "; using " + projectFileName);
        }

        int score = 40;
        signals.add(new AnalysisSignal("CONFIG", "dotnet_project", projectRepoPath, 40, "Found " + projectFileName));

        DotNetProject project = view.dotNetProject();
        boolean isTest = project.testProject();
        boolean isLibrary = !isTest && !project.isExecutableOutput();

        if (isTest) {
            signals.add(new AnalysisSignal("MODULE", "dotnet_test_project", projectRepoPath, 0,
                    "Configured as a .NET test project"));
        } else if (isLibrary) {
            signals.add(new AnalysisSignal("MODULE", "dotnet_library", projectRepoPath, 0,
                    "Configured as a .NET class library"));
        } else if (project.isWorker()) {
            signals.add(new AnalysisSignal("CONFIG", "dotnet_worker", projectRepoPath, 0,
                    "Uses Microsoft.NET.Sdk.Worker"));
        }

        List<String> sourceFiles = view.filesWithExtension(".cs", ".fs", ".vb").stream()
                .filter(file -> !view.isTestSource(file))
                .sorted(Comparator.comparingInt((String p) -> isProgramFile(p) ? 0 : 1).thenComparing(Comparator.naturalOrder()))
                .toList();
        if (!sourceFiles.isEmpty()) {
            signals.add(new AnalysisSignal("STRUCTURE", "dotnet_source_tree", sourceFiles.getFirst(), 20,
                    "Found " + sourceFiles.size() + " .NET source file(s)"));
            score += 20;
        }

        String entryEvidence = null;
        String entryDetail = null;
        if (!isTest && !isLibrary) {
            int inspected = 0;
            for (String src : sourceFiles) {
                if (inspected++ >= 60) break;
                String stripped = stripComments(view.readRepoFile(src).orElse(""));
                if (ENTRY_METHOD.matcher(stripped).find()) {
                    entryEvidence = src;
                    entryDetail = "Found .NET application entry point";
                    break;
                }
                if (entryEvidence == null && isProgramFile(src) && TOP_LEVEL_RUN.matcher(stripped).find()) {
                    entryEvidence = src;
                    entryDetail = "Found top-level .NET host startup in " + view.toAppRelativePath(src);
                }
            }
            if (entryEvidence != null) {
                signals.add(new AnalysisSignal("ENTRY_POINT", "dotnet_main_entrypoint", entryEvidence, 40, entryDetail));
                score += 40;
            }
        }

        boolean deployable = !isTest && !isLibrary && entryEvidence != null;

        String runtimeVersion = project.runtimeVersion();
        if (runtimeVersion == null) {
            runtimeVersion = "8.0";
            warnings.add("No explicit TargetFramework found; defaulting .NET runtime to 8.0");
        }

        Integer detectedPort = detectPort(view, signals);
        int port = detectedPort != null ? detectedPort : 8080;
        if (detectedPort == null && project.isWeb()) {
            warnings.add("No explicit HTTP port found; defaulting ASP.NET Core port to 8080");
        }

        String framework = project.isWeb() ? "ASP.NET Core" : project.isWorker() ? ".NET Worker" : ".NET";
        String assembly = project.assemblyName() != null
                ? project.assemblyName()
                : projectFileName.replaceFirst("\\.(cs|fs|vb)proj$", "");
        String baseImage = (project.isWeb() ? "mcr.microsoft.com/dotnet/aspnet:" : "mcr.microsoft.com/dotnet/runtime:")
                + runtimeVersion;
        BuildConfiguration buildConfig = new BuildConfiguration(
                baseImage,
                "dotnet publish " + projectFileName + " -c Release -o out",
                "dotnet " + assembly + ".dll",
                port,
                Map.of("DOTNET_VERSION", runtimeVersion)
        );

        return Optional.of(new StackDetection(
                view.appRoot(),
                ".NET",
                framework,
                runtimeVersion,
                "dotnet",
                port,
                score,
                deployable,
                buildConfig,
                signals,
                warnings
        ));
    }

    private Integer detectPort(RepositoryIndex.AppView view, List<AnalysisSignal> signals) {
        for (String rel : List.of("appsettings.json", "Properties/launchSettings.json", "Program.cs")) {
            Optional<String> contentOpt = view.readAppFile(rel);
            if (contentOpt.isEmpty()) continue;
            Matcher m = HTTP_PORT.matcher(contentOpt.get());
            if (m.find()) {
                int p = Integer.parseInt(m.group(1));
                if (p >= 1 && p <= 65535) {
                    signals.add(new AnalysisSignal("CONFIG", "dotnet_http_port", view.toRepoPath(rel), 0,
                            "Detected HTTP port " + p));
                    return p;
                }
            }
        }
        return null;
    }

    private static boolean isProgramFile(String path) {
        String lower = path.substring(path.lastIndexOf('/') + 1).toLowerCase();
        return lower.equals("program.cs") || lower.equals("program.fs") || lower.equals("program.vb");
    }

    private static String stripComments(String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/|//[^\\r\\n]*", "");
    }
}
