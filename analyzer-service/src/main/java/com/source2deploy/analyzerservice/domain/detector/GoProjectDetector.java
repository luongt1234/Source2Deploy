package com.source2deploy.analyzerservice.domain.detector;

import com.source2deploy.analyzerservice.domain.model.AnalysisSignal;
import com.source2deploy.analyzerservice.domain.model.BuildConfiguration;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Signal-based detector for Go modules, cmd/* executables, workspaces, libraries, and tests.
 */
public class GoProjectDetector implements ProjectTypeDetector {

    private static final Pattern GO_VERSION = Pattern.compile("(?m)^\\s*go\\s+(\\d+\\.\\d+)(?:\\.\\d+)?\\b");
    private static final Pattern PACKAGE_MAIN = Pattern.compile("(?m)^\\s*package\\s+main\\b");
    private static final Pattern FUNC_MAIN = Pattern.compile("(?m)^\\s*func\\s+main\\s*\\(\\s*\\)");
    private static final Pattern GO_PORT = Pattern.compile(
            "(?:ListenAndServe|Run|Start|Listen)\\s*\\(\\s*\"[^\"]*:(\\d{2,5})\"");

    @Override
    public String stackName() {
        return "Go";
    }

    @Override
    public Optional<StackDetection> detect(RepositoryIndex.AppView view) {
        List<AnalysisSignal> signals = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        boolean hasGoMod = view.hasFile("go.mod");
        boolean hasGoWork = view.hasFile("go.work");
        Optional<String> ancestorGoMod = !hasGoMod && isCmdSubdir(view.appRoot())
                ? view.findAncestorFile("go.mod")
                : Optional.empty();

        if (!hasGoMod && ancestorGoMod.isEmpty()) {
            if (hasGoWork) {
                signals.add(new AnalysisSignal("MODULE", "go_workspace", view.toRepoPath("go.work"), 40,
                        "Found go.work grouping child Go modules"));
                return Optional.of(new StackDetection(view.appRoot(), "Go", "Go Workspace", "1.22", "go",
                        8080, 40, false, null, signals, warnings));
            }
            return Optional.empty();
        }

        String goModPath = hasGoMod ? view.toRepoPath("go.mod") : ancestorGoMod.get();
        String goModContent = view.readRepoFile(goModPath).orElse("");
        int score = 40;
        signals.add(new AnalysisSignal("CONFIG", "go_mod", goModPath, 40,
                hasGoMod ? "Found go.mod" : "Inherits Go module from " + goModPath));

        List<String> goFiles = view.filesWithExtension(".go").stream()
                .filter(file -> !view.isTestSource(file))
                .sorted()
                .toList();
        if (!goFiles.isEmpty()) {
            signals.add(new AnalysisSignal("STRUCTURE", "go_source_tree", goFiles.getFirst(), 20,
                    "Found " + goFiles.size() + " Go source file(s)"));
            score += 20;
        }

        // Distinguish Go executable (package main + func main()) from reusable library package.
        // Only check top-level .go files in this appRoot (or all direct files in cmd/<name>) so nested
        // helper packages don't accidentally mark a library root as executable, and a library package
        // without main is never treated as deployable.
        String entryEvidence = null;
        boolean hasPackageMain = false;
        String funcMainFile = null;
        Integer detectedPort = null;
        int inspected = 0;
        for (String src : goFiles) {
            if (inspected++ >= 60) break;
            String stripped = stripComments(view.readRepoFile(src).orElse(""));
            if (detectedPort == null) {
                Matcher pm = GO_PORT.matcher(stripped);
                if (pm.find()) {
                    int p = Integer.parseInt(pm.group(1));
                    if (p >= 1 && p <= 65535) {
                        detectedPort = p;
                        signals.add(new AnalysisSignal("CONFIG", "go_listen_port", src, 0, "Detected listen port " + p));
                    }
                }
            }
            boolean directFile = !view.toAppRelativePath(src).contains("/");
            if (directFile && PACKAGE_MAIN.matcher(stripped).find()) {
                hasPackageMain = true;
                if (funcMainFile == null && FUNC_MAIN.matcher(stripped).find()) {
                    funcMainFile = src;
                }
            }
        }
        if (hasPackageMain && funcMainFile != null) {
            entryEvidence = funcMainFile;
        }

        if (entryEvidence != null) {
            signals.add(new AnalysisSignal("ENTRY_POINT", "go_main_entrypoint", entryEvidence, 40,
                    "Found package main with func main()"));
            score += 40;
        } else if (hasGoMod) {
            boolean hasChildCmd = view.hasChildRootMatching(child -> isCmdSubdir(child));
            if (hasChildCmd && goFiles.isEmpty()) {
                signals.add(new AnalysisSignal("MODULE", "go_module_aggregator", goModPath, 0,
                        "Go module root with cmd/* executables"));
            } else if (!goFiles.isEmpty()) {
                signals.add(new AnalysisSignal("MODULE", "go_package_library", goFiles.getFirst(), 0,
                        "Go library package without package main entry point"));
            }
        }

        boolean deployable = entryEvidence != null;

        Matcher ver = GO_VERSION.matcher(goModContent);
        String runtimeVersion = ver.find() ? ver.group(1) : "1.22";
        if (!ver.reset().find()) {
            warnings.add("No explicit Go version found in go.mod; defaulting to 1.22");
        }

        int port = detectedPort != null ? detectedPort : 8080;
        if (detectedPort == null && deployable) {
            warnings.add("No explicit listen port found; defaulting Go port to 8080");
        }

        String framework = detectFramework(goModContent);
        BuildConfiguration buildConfig = new BuildConfiguration(
                "golang:" + runtimeVersion + "-alpine",
                "go build -o app .",
                "./app",
                port,
                Map.of("GO_VERSION", runtimeVersion)
        );

        return Optional.of(new StackDetection(
                view.appRoot(),
                "Go",
                framework,
                runtimeVersion,
                "go",
                port,
                score,
                deployable,
                buildConfig,
                signals,
                warnings
        ));
    }

    static boolean isCmdSubdir(String root) {
        return root.matches("(^|.+/)cmd/[^/]+");
    }

    private static String detectFramework(String goMod) {
        if (goMod.contains("github.com/gin-gonic/gin")) return "Gin";
        if (goMod.contains("github.com/labstack/echo")) return "Echo";
        if (goMod.contains("github.com/gofiber/fiber")) return "Fiber";
        if (goMod.contains("github.com/go-chi/chi")) return "Chi";
        if (goMod.contains("google.golang.org/grpc")) return "gRPC";
        return "Go";
    }

    private static String stripComments(String source) {
        return source.replaceAll("(?s)/\\*.*?\\*/|//[^\\r\\n]*", "");
    }
}
