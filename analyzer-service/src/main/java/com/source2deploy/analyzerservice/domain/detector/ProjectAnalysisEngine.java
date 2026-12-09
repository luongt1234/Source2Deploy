package com.source2deploy.analyzerservice.domain.detector;

import com.source2deploy.analyzerservice.domain.model.AnalysisResult;
import com.source2deploy.analyzerservice.domain.model.AnalysisSignal;
import com.source2deploy.analyzerservice.domain.model.BuildPlan;
import com.source2deploy.analyzerservice.domain.model.CandidateApplication;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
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
        RepositoryIndex index = scanner.scan(workspaceRoot);
        if (index.isEmpty()) {
            return AnalysisOutcome.failure("EMPTY_REPOSITORY",
                    "Snapshot repository contains no analyzable files",
                    List.of(), List.of(), List.of());
        }

        Set<String> allCandidateRoots = discoverCandidateRoots(index);
        if (requestedAppRoot != null && !requestedAppRoot.isBlank()) {
            String normalizedRequested = RepositoryIndex.normalizeRoot(requestedAppRoot);
            boolean existsInIndex = ".".equals(normalizedRequested)
                    || index.allFiles().stream().anyMatch(f -> f.startsWith(normalizedRequested + "/"));
            if (!existsInIndex) {
                return AnalysisOutcome.failure("INVALID_APP_ROOT",
                        "Requested appRoot does not exist in snapshot: " + normalizedRequested,
                        List.of(), List.of(), List.of());
            }
            return evaluateSingleRoot(index, normalizedRequested, allCandidateRoots, sourceSnapshotId);
        }

        if (allCandidateRoots.isEmpty()) {
            return AnalysisOutcome.failure("UNSUPPORTED_STACK",
                    "No supported project manifest, source stack, or Dockerfile detected",
                    List.of(), List.of(), List.of());
        }

        List<RootEvaluation> qualifiedRoots = new ArrayList<>();
        List<CandidateApplication> allCandidates = new ArrayList<>();

        for (String root : allCandidateRoots) {
            RootEvaluation eval = inspectRoot(index, root, allCandidateRoots);
            allCandidates.addAll(eval.candidates());
            if (eval.deployable()) {
                qualifiedRoots.add(eval);
            }
        }

        if (qualifiedRoots.isEmpty()) {
            return AnalysisOutcome.failure("UNSUPPORTED_STACK",
                    "No deployable application reached the minimum confidence threshold (" + DETECTION_THRESHOLD + ")",
                    flattenSignals(allCandidates), List.of(), allCandidates);
        }

        if (qualifiedRoots.size() > 1) {
            List<CandidateApplication> deployableCandidates = qualifiedRoots.stream()
                    .flatMap(r -> r.candidates().stream())
                    .toList();
            return AnalysisOutcome.failure("AMBIGUOUS_PROJECT",
                    "Multiple deployable applications detected (" + qualifiedRoots.stream().map(RootEvaluation::appRoot).toList()
                            + "); specify appRoot to select one",
                    flattenSignals(deployableCandidates), List.of(), deployableCandidates);
        }

        return finalizeRoot(qualifiedRoots.get(0), sourceSnapshotId);
    }

    private AnalysisOutcome evaluateSingleRoot(RepositoryIndex index,
                                               String appRoot,
                                               Set<String> allCandidateRoots,
                                               UUID sourceSnapshotId) {
        RootEvaluation eval = inspectRoot(index, appRoot, allCandidateRoots);
        if (!eval.deployable()) {
            return AnalysisOutcome.failure("UNSUPPORTED_STACK",
                    "No deployable stack or Dockerfile detected under appRoot: " + appRoot,
                    flattenSignals(eval.candidates()), List.of(), eval.candidates());
        }
        return finalizeRoot(eval, sourceSnapshotId);
    }

    private RootEvaluation inspectRoot(RepositoryIndex index, String appRoot, Set<String> allCandidateRoots) {
        RepositoryIndex.AppView view = index.viewFor(appRoot, allCandidateRoots);
        Optional<DockerfileInspector.DockerfileMetadata> dockerOpt = dockerfileInspector.inspect(view);

        List<ProjectTypeDetector.StackDetection> detections = new ArrayList<>();
        for (ProjectTypeDetector detector : detectors) {
            detector.detect(view).ifPresent(detections::add);
        }

        List<ProjectTypeDetector.StackDetection> qualifiedStacks = detections.stream()
                .filter(d -> d.score() >= DETECTION_THRESHOLD && (d.deployable() || dockerOpt.isPresent()))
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

        boolean deployable = !qualifiedStacks.isEmpty() || dockerOpt.isPresent();
        return new RootEvaluation(appRoot, qualifiedStacks, dockerOpt.orElse(null), candidates, deployable);
    }

    private AnalysisOutcome finalizeRoot(RootEvaluation eval, UUID sourceSnapshotId) {
        List<ProjectTypeDetector.StackDetection> stacks = eval.qualifiedStacks();
        DockerfileInspector.DockerfileMetadata docker = eval.dockerfile();

        // Check tie between top 2 language stacks inside the same appRoot
        if (stacks.size() >= 2 && stacks.get(0).score() == stacks.get(1).score()) {
            return AnalysisOutcome.failure("AMBIGUOUS_PROJECT",
                    "Multiple stacks tied with score " + stacks.get(0).score() + " in appRoot " + eval.appRoot(),
                    flattenSignals(eval.candidates()), List.of(), eval.candidates());
        }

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
        int confidence = primary != null ? Math.max(primary.score(), docker != null ? 80 : 0) : 80;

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
        return new LinkedHashSet<>(roots);
    }

    private List<AnalysisSignal> flattenSignals(List<CandidateApplication> candidates) {
        List<AnalysisSignal> all = new ArrayList<>();
        for (CandidateApplication c : candidates) {
            all.addAll(c.signals());
        }
        return all;
    }

    private record RootEvaluation(
            String appRoot,
            List<ProjectTypeDetector.StackDetection> qualifiedStacks,
            DockerfileInspector.DockerfileMetadata dockerfile,
            List<CandidateApplication> candidates,
            boolean deployable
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
