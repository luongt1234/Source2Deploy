package com.source2deploy.analyzerservice.domain.detector;

import com.source2deploy.analyzerservice.domain.model.AnalysisResult;
import com.source2deploy.analyzerservice.domain.model.AnalysisSignal;
import com.source2deploy.analyzerservice.domain.model.BuildPlan;
import com.source2deploy.analyzerservice.domain.model.BuildLayout;
import com.source2deploy.analyzerservice.domain.model.BuildSettings;
import com.source2deploy.analyzerservice.domain.model.PlanningException;
import com.source2deploy.analyzerservice.domain.model.CandidateApplication;
import com.source2deploy.analyzerservice.domain.model.RepositoryComponent;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Multi-detector analysis engine that scans a repository workspace once, discovers candidate appRoots,
 * scores stacks independently, enforces ambiguity rules, and builds a versioned {@link BuildPlan}.
 */
public class ProjectAnalysisEngine {

    public static final int DETECTION_THRESHOLD = 60;

    private static final Set<String> ROOT_MANIFEST_FILES = Set.of(
            "pom.xml", "build.gradle", "build.gradle.kts",
            "package.json",
            "pyproject.toml", "requirements.txt", "Pipfile", "setup.py",
            "go.mod", "go.work",
            "Dockerfile"
    );

    private final RepositoryScanner scanner;
    private final List<ProjectTypeDetector> detectors;
    private final DockerfileInspector dockerfileInspector;

    public ProjectAnalysisEngine() {
        this(
                new RepositoryScanner(),
                List.of(
                        new JavaProjectDetector(),
                        new NodeProjectDetector(),
                        new PythonProjectDetector(),
                        new DotNetProjectDetector(),
                        new GoProjectDetector()
                ),
                new DockerfileInspector()
        );
    }

    public ProjectAnalysisEngine(RepositoryScanner scanner,
                                 List<ProjectTypeDetector> detectors,
                                 DockerfileInspector dockerfileInspector) {
        this.scanner = scanner;
        this.detectors = List.copyOf(detectors);
        this.dockerfileInspector = dockerfileInspector;
    }

    public AnalysisOutcome analyze(Path workspaceRoot, UUID sourceSnapshotId, String requestedAppRoot) {
        try {
            return discover(workspaceRoot).select(sourceSnapshotId, requestedAppRoot);
        } catch (PlanningException failure) {
            return planningFailure(failure);
        }
    }

    private static AnalysisOutcome planningFailure(PlanningException failure) {
        return AnalysisOutcome.failure(failure.code(), failure.getMessage(), List.of(), List.of(), List.of());
    }

    public Discovery discover(Path workspaceRoot) {
        return discover(workspaceRoot, Map.of());
    }

    public Discovery discover(Path workspaceRoot, Map<String, BuildSettings> settings) {
        RepositoryIndex index = scanner.scan(workspaceRoot);
        if (index.isEmpty()) return new Discovery(List.of());
        var roots = discoverCandidateRoots(index);
        var compose = new ComposeCatalog(index, roots);
        if (!roots.containsAll(settings.keySet()))
            throw new PlanningException("INVALID_APP_ROOT", "Unknown root in confirmed settings");
        var views = index.viewsFor(roots);
        var resolver = new BuildLayoutResolver(index, compose, new MavenReactor(views), views, dockerfileInspector, settings);
        return new Discovery(views.stream().map(view -> inspectRoot(view, resolver)).toList());
    }

    /** A snapshot can be inspected once, then selected without reopening the workspace. */
    public final class Discovery {
        private final List<RootEvaluation> roots;

        private Discovery(List<RootEvaluation> roots) {
            this.roots = List.copyOf(roots);
        }

        public List<RepositoryComponent> components() {
            return roots.stream().map(RootEvaluation::component).toList();
        }

        public List<RepositoryComponent> services() {
            return components().stream().filter(RepositoryComponent::deployable).toList();
        }

        public BuildLayout layout(String root) {
            var match = roots.stream().filter(r -> r.appRoot().equals(root)).findFirst()
                    .orElseThrow(() -> new PlanningException("INVALID_APP_ROOT", "Unknown root " + root));
            if (match.problem() != null) throw match.problem();
            return match.layout();
        }

        public AnalysisOutcome select(UUID sourceSnapshotId, String requestedAppRoot) {
            if (roots.isEmpty()) {
                return AnalysisOutcome.failure("EMPTY_REPOSITORY", "Snapshot repository contains no analyzable files",
                        List.of(), List.of(), List.of());
            }
            if (requestedAppRoot != null && !requestedAppRoot.isBlank()) {
                String requested = RepositoryIndex.normalizeRoot(requestedAppRoot);
                for (var root : roots) {
                    if (!root.appRoot().equals(requested)) continue;
                    if (root.problem() != null) return planningFailure(root.problem());
                    var component = root.component();
                    if (component.deployable()) return finalizeRoot(root, sourceSnapshotId);
                    return AnalysisOutcome.failure(component.requiresConfirmation() ? "AMBIGUOUS_PROJECT" : "UNSUPPORTED_STACK",
                            component.reason(), component.signals(), List.of(), root.candidates());
                }
                return AnalysisOutcome.failure("INVALID_APP_ROOT", "Unknown appRoot: " + requested,
                        List.of(), List.of(), List.of());
            }

            for (var root : roots) {
                if (root.problem() != null) return planningFailure(root.problem());
            }
            var choices = roots.stream().filter(r -> r.component().deployable()
                    || r.component().requiresConfirmation()).toList();
            if (choices.isEmpty()) {
                return AnalysisOutcome.failure("UNSUPPORTED_STACK", "No deployable application detected",
                        roots.stream().flatMap(r -> r.component().signals().stream()).toList(), List.of(), List.of());
            }
            if (choices.size() == 1 && choices.getFirst().component().deployable()) {
                return finalizeRoot(choices.getFirst(), sourceSnapshotId);
            }
            var candidates = choices.stream().flatMap(r -> r.candidates().stream()).toList();
            String reason = choices.size() == 1 ? choices.getFirst().component().reason()
                    : "Multiple candidate applications detected " + choices.stream().map(RootEvaluation::appRoot).toList()
                    + "; specify appRoot to select one";
            return AnalysisOutcome.failure("AMBIGUOUS_PROJECT", reason,
                    choices.stream().flatMap(r -> r.component().signals().stream()).toList(), List.of(), candidates);
        }
    }

    private RootEvaluation inspectRoot(RepositoryIndex.AppView view, BuildLayoutResolver resolver) {
        String appRoot = view.appRoot();
        BuildLayoutResolver.Resolution resolution;
        try {
            resolution = resolver.resolveFor(view);
        } catch (PlanningException failure) {
            var component = new RepositoryComponent(appRoot, RepositoryComponent.Kind.UNKNOWN, 0,
                    failure.getMessage(), true, List.of());
            return new RootEvaluation(appRoot, List.of(), null, List.of(), component, null, failure);
        }
        var dockerOpt = Optional.ofNullable(resolution.dockerfile());

        List<ProjectTypeDetector.StackDetection> detections = new ArrayList<>();
        for (ProjectTypeDetector detector : detectors) {
            detector.detect(view).ifPresent(detections::add);
        }

        List<ProjectTypeDetector.StackDetection> qualifiedStacks = detections.stream()
                .filter(d -> d.score() >= DETECTION_THRESHOLD && d.deployable())
                .sorted(Comparator.comparingInt(ProjectTypeDetector.StackDetection::score).reversed()
                        .thenComparing(ProjectTypeDetector.StackDetection::language))
                .toList();

        List<CandidateApplication> candidates = new ArrayList<>();
        for (ProjectTypeDetector.StackDetection d : qualifiedStacks) {
            candidates.add(new CandidateApplication(appRoot, d.language(), d.framework(), d.score(), d.signals()));
        }
        if (qualifiedStacks.isEmpty() && dockerOpt.isPresent()) {
            DockerfileInspector.DockerfileMetadata dm = dockerOpt.get();
            candidates.add(new CandidateApplication(appRoot, "Custom", "Dockerfile", 80, dm.signals()));
        }

        var component = ComponentClassifier.classify(view, detections, qualifiedStacks, dockerOpt.orElse(null));
        if (component.deployable() && dockerOpt.isEmpty() && !resolution.layout().sourceModules().isEmpty()) {
            return new RootEvaluation(appRoot, qualifiedStacks, null, List.copyOf(candidates), component,
                    resolution.layout(), new PlanningException("BUILD_CONTEXT_INCOMPLETE",
                    "Generated recipes cannot compile sibling modules. Provide a reactor Dockerfile for " + appRoot));
        }
        return new RootEvaluation(appRoot, qualifiedStacks, dockerOpt.orElse(null),
                List.copyOf(candidates), component, resolution.layout(), null);
    }

    private AnalysisOutcome finalizeRoot(RootEvaluation eval, UUID sourceSnapshotId) {
        List<ProjectTypeDetector.StackDetection> stacks = eval.qualifiedStacks();
        DockerfileInspector.DockerfileMetadata docker = eval.dockerfile();

        List<AnalysisSignal> signals = new ArrayList<>();
        signals.add(new AnalysisSignal("BUILD_CONTEXT", eval.layout().origin(), eval.layout().evidencePath(),
                0, "Build context " + eval.layout().buildContext()));
        List<String> warnings = new ArrayList<>();

        if (docker != null) {
            signals.addAll(docker.signals());
            warnings.addAll(docker.warnings());
        }

        ProjectTypeDetector.StackDetection primary = stacks.isEmpty() ? null : stacks.get(0);
        if (primary != null) {
            signals.addAll(primary.signals());
            warnings.addAll(primary.warnings());
        }

        String language = primary != null ? primary.language() : "Custom";
        String framework = primary != null ? primary.framework() : "Dockerfile";
        String runtimeVersion = primary != null ? primary.runtimeVersion() : "custom";
        String buildTool = primary != null ? primary.buildTool() : "docker";
        int confidence = eval.component().confidence();

        int port;
        if (docker != null && docker.exposedPort() != null) {
            port = docker.exposedPort();
        } else if (primary != null) {
            port = primary.port();
        } else {
            port = 8080;
            warnings.add("Dockerfile has no EXPOSE instruction; defaulting targetPort to 8080");
        }

        BuildPlan buildPlan;
        String dockerfilePath = null;
        if (docker != null) {
            dockerfilePath = docker.dockerfilePath();
            buildPlan = BuildPlan.existingDockerfile(
                    sourceSnapshotId,
                    eval.appRoot(),
                    eval.layout().buildContext(),
                    docker.dockerfilePath(),
                    port
            );
        } else {
            if (primary == null || primary.buildConfiguration() == null) {
                return AnalysisOutcome.failure("INCOMPLETE_BUILD_CONFIG",
                        "Detected " + language + " in " + eval.appRoot()
                                + " but could not determine a safe production build/start command and no Dockerfile exists",
                        signals, warnings, eval.candidates());
            }
            buildPlan = BuildPlan.generatedConfig(
                    sourceSnapshotId,
                    eval.appRoot(),
                    eval.layout().buildContext(),
                    primary.buildConfiguration(),
                    port
            );
        }

        AnalysisResult result = new AnalysisResult(
                language,
                framework,
                runtimeVersion,
                buildTool,
                port,
                dockerfilePath,
                eval.appRoot(),
                buildPlan,
                confidence,
                signals,
                warnings,
                eval.candidates()
        );
        return AnalysisOutcome.success(result);
    }

    private Set<String> discoverCandidateRoots(RepositoryIndex index) {
        TreeSet<String> roots = new TreeSet<>();
        for (String file : index.allFiles()) {
            int lastSlash = file.lastIndexOf('/');
            String fileName = lastSlash >= 0 ? file.substring(lastSlash + 1) : file;
            String parentDir = lastSlash >= 0 ? file.substring(0, lastSlash) : ".";

            if (fileName.endsWith(".sql") && ComponentClassifier.isMigrationRoot(parentDir)
                    && !parentDir.startsWith("src/") && !parentDir.contains("/src/")) {
                roots.add(parentDir);
            }
            if (ROOT_MANIFEST_FILES.contains(fileName)) {
                if ("Dockerfile".equals(fileName) && ("docker".equals(parentDir) || parentDir.endsWith("/docker"))) {
                    String grandParent = "docker".equals(parentDir)
                            ? "."
                            : parentDir.substring(0, parentDir.length() - "/docker".length());
                    roots.add(grandParent);
                } else {
                    roots.add(parentDir);
                }
            } else if (fileName.endsWith(".csproj") || fileName.endsWith(".fsproj")
                    || fileName.endsWith(".vbproj") || fileName.endsWith(".sln")) {
                roots.add(parentDir);
            } else if (fileName.endsWith(".go") && !fileName.endsWith("_test.go")
                    && GoProjectDetector.isCmdSubdir(parentDir)
                    && hasAncestorGoMod(index, parentDir)) {
                roots.add(parentDir);
            }
        }
        if (roots.isEmpty()) {
            roots.add(".");
        }
        return roots;
    }

    private static boolean hasAncestorGoMod(RepositoryIndex index, String dir) {
        String current = dir;
        while (!".".equals(current)) {
            current = SnapshotPaths.parent(current);
            String candidate = ".".equals(current) ? "go.mod" : current + "/go.mod";
            if (index.containsFile(candidate)) return true;
        }
        return false;
    }

    private record RootEvaluation(
            String appRoot,
            List<ProjectTypeDetector.StackDetection> qualifiedStacks,
            DockerfileInspector.DockerfileMetadata dockerfile,
            List<CandidateApplication> candidates,
            RepositoryComponent component,
            BuildLayout layout,
            PlanningException problem
    ) {}

    public record AnalysisOutcome(
            boolean success,
            AnalysisResult result,
            String errorCode,
            String errorMessage,
            List<AnalysisSignal> signals,
            List<String> warnings,
            List<CandidateApplication> candidates
    ) {
        public static AnalysisOutcome success(AnalysisResult result) {
            return new AnalysisOutcome(true, result, null, null, result.signals(), result.warnings(), result.candidates());
        }

        public static AnalysisOutcome failure(String errorCode,
                                              String errorMessage,
                                              List<AnalysisSignal> signals,
                                              List<String> warnings,
                                              List<CandidateApplication> candidates) {
            return new AnalysisOutcome(false, null, errorCode, errorMessage,
                    signals != null ? List.copyOf(signals) : List.of(),
                    warnings != null ? List.copyOf(warnings) : List.of(),
                    candidates != null ? List.copyOf(candidates) : List.of());
        }
    }
}
