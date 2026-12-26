package com.source2deploy.analyzerservice.domain.detector;

import com.source2deploy.analyzerservice.domain.model.BuildLayout;
import com.source2deploy.analyzerservice.domain.model.BuildSettings;
import com.source2deploy.analyzerservice.domain.model.PlanningException;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

import static com.source2deploy.analyzerservice.domain.detector.SnapshotPaths.*;

final class BuildLayoutResolver {
    record Resolution(BuildLayout layout, DockerfileInspector.DockerfileMetadata dockerfile) {}

    private final RepositoryIndex index;
    private final ComposeCatalog compose;
    private final MavenReactor maven;
    private final Map<String, List<String>> dotNetReferences;
    private final DockerfileInspector inspector;
    private final Map<String, BuildSettings> settings;

    BuildLayoutResolver(RepositoryIndex index, ComposeCatalog compose, MavenReactor maven,
                        List<RepositoryIndex.AppView> views,
                        DockerfileInspector inspector, Map<String, BuildSettings> settings) {
        this.index = index;
        this.compose = compose;
        this.maven = maven;
        this.dotNetReferences = resolveDotNetReferences(views);
        this.inspector = inspector;
        this.settings = Map.copyOf(settings);
    }

    private static Map<String, List<String>> resolveDotNetReferences(List<RepositoryIndex.AppView> views) {
        var direct = new HashMap<String, List<String>>();
        var roots = new java.util.HashSet<String>();
        for (var view : views) {
            roots.add(view.appRoot());
        }
        for (var view : views) {
            var refs = view.dotNetProject().projectReferences();
            if (refs.isEmpty()) continue;
            var targets = new ArrayList<String>();
            for (var ref : refs) {
                try {
                    String resolved = resolve(view.appRoot(), ref);
                    String targetRoot = resolved.endsWith(".csproj") || resolved.endsWith(".fsproj") || resolved.endsWith(".vbproj")
                            ? parent(resolved) : resolved;
                    if (roots.contains(targetRoot) && !targetRoot.equals(view.appRoot())) {
                        targets.add(targetRoot);
                    }
                } catch (PlanningException ignored) {
                    // External project reference outside snapshot handled by context validation if needed
                }
            }
            if (!targets.isEmpty()) direct.put(view.appRoot(), targets);
        }
        var transitive = new HashMap<String, List<String>>();
        for (String root : direct.keySet()) {
            var seen = new TreeSet<String>();
            var queue = new ArrayDeque<>(direct.get(root));
            while (!queue.isEmpty()) {
                String next = queue.removeFirst();
                if (!next.equals(root) && seen.add(next)) {
                    queue.addAll(direct.getOrDefault(next, List.of()));
                }
            }
            if (!seen.isEmpty()) transitive.put(root, List.copyOf(seen));
        }
        return transitive;
    }

    Resolution resolveFor(RepositoryIndex.AppView view) {
        String root = view.appRoot();
        var override = settings.get(root);
        var entries = compose.entries(root);
        boolean confirmed = override != null && override.buildContext() != null && override.dockerfilePath() != null;
        if (entries.size() > 1 && !confirmed)
            throw new PlanningException("BUILD_CONTEXT_AMBIGUOUS", "Multiple Compose builds for " + root);
        if (entries.size() > 1) {
            var matches = entries.stream().filter(e -> resolve(".", override.buildContext()).equals(e.context())
                    && resolve(".", override.dockerfilePath()).equals(e.dockerfile())).toList();
            if (matches.size() != 1)
                throw new PlanningException("BUILD_CONTEXT_AMBIGUOUS", "Select one Compose build for " + root);
            entries = matches;
        }
        var entry = entries.isEmpty() ? null : entries.getFirst();
        if (entry != null && entry.problem() != null
                && !(confirmed && "BUILD_CONTEXT_AMBIGUOUS".equals(entry.problem().code()))) throw entry.problem();

        String defaultPath = inspector.defaultPath(view);
        String file = defaultPath == null ? null : view.toRepoPath(defaultPath);
        String context = root;
        String origin = "STACK";
        String evidence = root;
        if (entry != null) {
            file = entry.dockerfile();
            context = entry.context();
            origin = "COMPOSE";
            evidence = entry.file();
        }
        if (override != null && (override.buildContext() != null || override.dockerfilePath() != null)) {
            if (override.buildContext() != null) context = resolve(".", override.buildContext());
            if (override.dockerfilePath() != null) file = resolve(".", override.dockerfilePath());
            origin = "CONFIRMED";
            evidence = root;
        }
        if (file != null && !index.containsFile(file))
            throw new PlanningException("DOCKERFILE_MISSING", "Missing Dockerfile for " + root);
        String content = file == null ? "" : index.readText(file).orElse("");
        var inputs = maven.inputs(root, content);
        if (inputs.needsReactor() && entry == null && file != null
                && (override == null || override.buildContext() == null)) {
            if (!inputs.reactorCommand())
                throw new PlanningException("BUILD_CONTEXT_AMBIGUOUS", "Confirm context for Maven inputs of " + root);
            context = inputs.reactor();
            origin = "MAVEN_REACTOR";
            evidence = resolve(context, "pom.xml");
        }
        if (index.hasLink(context, file))
            throw new PlanningException("BUILD_PATH_INVALID", "Symbolic link inside selected build inputs");
        if (!contains(context, root) || (file != null && inputs.needsReactor() && !contains(context, inputs.reactor()))) {
            throw new PlanningException("BUILD_CONTEXT_INCOMPLETE", "Context cannot supply project inputs for " + root);
        }
        if (file == null && !context.equals(root))
            throw new PlanningException("BUILD_CONTEXT_INCOMPLETE", "Generated recipes require the application context");

        var modules = new TreeSet<>(inputs.modules());
        modules.addAll(dotNetReferences.getOrDefault(root, List.of()));
        if (file != null) {
            for (String dep : dotNetReferences.getOrDefault(root, List.of())) {
                if (!contains(context, dep)) {
                    throw new PlanningException("BUILD_CONTEXT_INCOMPLETE",
                            "Context cannot supply referenced .NET project " + dep + " for " + root);
                }
            }
        }
        var builds = override != null && override.buildDependsOn() != null ? override.buildDependsOn() : List.<String>of();
        List<String> waits = entry == null ? List.of() : entry.readyAfter();
        if (override != null && override.readyAfter() != null) waits = override.readyAfter();
        String key = entry != null ? entry.key() : root.equals(".") ? "app" : normalizeServiceKey(name(root));
        var layout = new BuildLayout(key, context, file, List.copyOf(modules), builds, waits,
                entry == null ? List.of() : entry.links(), evidence, origin,
                override != null && (override.buildDependsOn() != null || override.readyAfter() != null));
        return new Resolution(layout, file == null ? null : inspector.inspect(file, content));
    }

    private static String normalizeServiceKey(String raw) {
        String normalized = raw.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9._-]+", "-")
                .replaceAll("[._-]{2,}", "-")
                .replaceAll("^[._-]+|[._-]+$", "");
        return normalized.isEmpty() ? "app" : normalized;
    }
}
