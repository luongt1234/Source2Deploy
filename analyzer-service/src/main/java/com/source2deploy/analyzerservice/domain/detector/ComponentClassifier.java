package com.source2deploy.analyzerservice.domain.detector;

import com.source2deploy.analyzerservice.domain.model.AnalysisSignal;
import com.source2deploy.analyzerservice.domain.model.RepositoryComponent;
import com.source2deploy.analyzerservice.domain.model.RepositoryComponent.Kind;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static com.source2deploy.analyzerservice.domain.model.RepositoryComponent.Kind.*;

/** Combines independent stack signals. A directory name alone never makes a component runnable. */
final class ComponentClassifier {
    private ComponentClassifier() {}

    static RepositoryComponent classify(RepositoryIndex.AppView view,
                                        List<ProjectTypeDetector.StackDetection> detections,
                                        List<ProjectTypeDetector.StackDetection> runnable,
                                        DockerfileInspector.DockerfileMetadata docker) {
        var evidence = new ArrayList<AnalysisSignal>();
        for (var stack : detections) {
            if (stack.signals().stream().anyMatch(s -> !"STRUCTURE".equals(s.category()))) {
                evidence.addAll(stack.signals());
            }
        }
        if (docker != null) evidence.addAll(docker.signals());
        String root = view.appRoot();
        String name = basename(root);
        var sources = view.filesWithExtension(".java", ".kt", ".js", ".mjs", ".ts", ".tsx", ".jsx", ".py",
                ".cs", ".fs", ".vb", ".go");
        boolean testsOnly = !sources.isEmpty() && sources.stream().allMatch(view::isTestSource);
        boolean dockerReady = docker != null && docker.baseImage() != null;
        boolean executable = !runnable.isEmpty() || dockerReady;
        boolean packaging = has(evidence, "java_packaging_plugin");

        if (("/" + root + "/").contains("/src/test/") || ("/" + root + "/").contains("/tests/")) {
            return new RepositoryComponent(root, TEST, 90, "Project nested inside test resources", false, evidence);
        }

        Kind role = null;
        String reason = null;
        if (has(evidence, "maven_aggregator") || has(evidence, "node_workspace")
                || has(evidence, "dotnet_solution") || has(evidence, "go_workspace")
                || has(evidence, "go_module_aggregator")) {
            role = AGGREGATOR;
            reason = "Parent project groups child modules";
        } else if (has(evidence, "dotnet_test_project") || testsOnly
                || Set.of("test", "tests", "integration-tests", "e2e").contains(name)) {
            role = TEST;
            reason = "Test-only sources or dedicated test module";
        } else if (isMigrationRoot(root)) {
            role = MIGRATION;
            reason = "Dedicated database migration module";
        } else if (has(evidence, "node_cli") || Set.of("tools", "tool", "scripts", "codegen", "cli").contains(name)) {
            role = TOOL;
            reason = "Command-line tool or generator";
        } else if (has(evidence, "java_library") || has(evidence, "node_library")
                || has(evidence, "dotnet_library") || has(evidence, "go_package_library")) {
            role = LIBRARY;
            reason = "Explicit library configuration";
        }

        if (role != null) {
            String path = testsOnly ? sources.getFirst() : root;
            evidence.add(new AnalysisSignal("MODULE", "component_role", path, 0, reason));
            if (executable) {
                return new RepositoryComponent(root, UNKNOWN, 0, reason + " conflicts with runtime evidence",
                        true, evidence);
            }
            return new RepositoryComponent(root, role, 90, reason, false, evidence);
        }
        if (runnable.size() > 1) {
            return new RepositoryComponent(root, UNKNOWN, 0, "Multiple executable stacks in the same root",
                    true, evidence);
        }
        if (docker != null && !dockerReady) {
            return new RepositoryComponent(root, UNKNOWN, 0, "Dockerfile has no readable FROM instruction",
                    true, evidence);
        }
        if (executable) {
            boolean worker = has(evidence, "dotnet_worker")
                    || name.matches("(^|.*[-_.])(worker|workers|consumer|consumers)")
                    || evidence.stream().anyMatch(s -> "ENTRY_POINT".equals(s.category())
                    && s.evidencePath().matches(".*(Worker|Consumer)\\.(java|kt|cs|go)$"));
            String detail = runnable.isEmpty() ? "Dockerfile defines a runtime image"
                    : "Detected " + runnable.getFirst().language() + " entry point";
            int score = runnable.isEmpty() ? 80 : Math.min(100, runnable.getFirst().score());
            return new RepositoryComponent(root, worker ? WORKER : APPLICATION, score,
                    worker ? detail + " for a worker" : detail, false, evidence);
        }
        if (packaging) {
            return new RepositoryComponent(root, UNKNOWN, 40,
                    "Packaging plugin found without an executable entry point", false, evidence);
        }
        if (!sources.isEmpty() && detections.stream().anyMatch(d -> d.score() >= ProjectAnalysisEngine.DETECTION_THRESHOLD)) {
            return new RepositoryComponent(root, LIBRARY, 60,
                    "Source module without an executable entry point", false, evidence);
        }
        return new RepositoryComponent(root, UNKNOWN, 0, "Insufficient evidence of a runnable application",
                false, evidence);
    }

    private static boolean has(List<AnalysisSignal> signals, String name) {
        return signals.stream().anyMatch(signal -> signal.name().equals(name));
    }

    static boolean isMigrationRoot(String path) {
        return Set.of("migration", "migrations", "migrator", "db-migration", "db-migrations").contains(basename(path));
    }

    private static String basename(String path) {
        return path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
    }
}
