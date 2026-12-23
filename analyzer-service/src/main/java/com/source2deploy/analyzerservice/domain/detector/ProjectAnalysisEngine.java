package com.source2deploy.analyzerservice.domain.detector;

import com.source2deploy.analyzerservice.domain.model.AnalysisResult;
import com.source2deploy.analyzerservice.domain.model.AnalysisSignal;
import com.source2deploy.analyzerservice.domain.model.BuildPlan;
import com.source2deploy.analyzerservice.domain.model.CandidateApplication;
import com.source2deploy.analyzerservice.domain.model.RepositoryComponent;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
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
            "Dockerfile"
    );

    private final RepositoryScanner scanner;
    private final List<ProjectTypeDetector> detectors;
    private final DockerfileInspector dockerfileInspector;

    public ProjectAnalysisEngine() {
        this(
                new RepositoryScanner(),
                List.of(new JavaProjectDetector(), new NodeProjectDetector(), new PythonProjectDetector()),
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
        return discover(workspaceRoot).select(sourceSnapshotId, requestedAppRoot);
    }

    public Discovery discover(Path workspaceRoot) {
        RepositoryIndex index = scanner.scan(workspaceRoot);
        if (index.isEmpty()) return new Discovery(List.of());
        return new Discovery(index.viewsFor(discoverCandidateRoots(index)).stream()
                .map(this::inspectRoot).toList());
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

        public AnalysisOutcome select(UUID sourceSnapshotId, String requestedAppRoot) {
            if (roots.isEmpty()) {
                return AnalysisOutcome.failure("EMPTY_REPOSITORY", "Snapshot repository contains no analyzable files",
                        List.of(), List.of(), List.of());
            }
            if (requestedAppRoot != null && !requestedAppRoot.isBlank()) {
                String requested = RepositoryIndex.normalizeRoot(requestedAppRoot);
                for (var root : roots) {
                    if (!root.appRoot().equals(requested)) continue;
                    var component = root.component();
                    if (component.deployable()) return finalizeRoot(root, sourceSnapshotId);
                    return AnalysisOutcome.failure(component.requiresConfirmation() ? "AMBIGUOUS_PROJECT" : "UNSUPPORTED_STACK",
                            component.reason(), component.signals(), List.of(), root.candidates());
                }
                return AnalysisOutcome.failure("INVALID_APP_ROOT", "Unknown appRoot: " + requested,
                        List.of(), List.of(), List.of());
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

    private RootEvaluation inspectRoot(RepositoryIndex.AppView view) {
        String appRoot = view.appRoot();
        Optional<DockerfileInspector.DockerfileMetadata> dockerOpt = dockerfileInspector.inspect(view);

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
        return new RootEvaluation(appRoot, qualifiedStacks, dockerOpt.orElse(null),
                List.copyOf(candidates), component);
    }

    private AnalysisOutcome finalizeRoot(RootEvaluation eval, UUID sourceSnapshotId) {
        List<ProjectTypeDetector.StackDetection> stacks = eval.qualifiedStacks();
        DockerfileInspector.DockerfileMetadata docker = eval.dockerfile();

        List<AnalysisSignal> signals = new ArrayList<>();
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
                    eval.appRoot(),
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
                    eval.appRoot(),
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
            }
        }
        if (roots.isEmpty()) {
            roots.add(".");
        }
        return roots;
    }

    private record RootEvaluation(
            String appRoot,
            List<ProjectTypeDetector.StackDetection> qualifiedStacks,
            DockerfileInspector.DockerfileMetadata dockerfile,
            List<CandidateApplication> candidates,
            RepositoryComponent component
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
