package com.source2deploy.analyzerservice.domain.detector;

import com.source2deploy.analyzerservice.domain.model.PlanningException;

import java.util.*;
import java.util.regex.Pattern;

/** Source dependencies in a Maven reactor are compiled inside each job, not scheduled as image builds. */
final class MavenReactor {
    private final Map<String, MavenPom> projects = new HashMap<>();
    private final Map<String, String> aggregators = new HashMap<>();
    private final Set<String> validatedReactors = new HashSet<>();
    private final Map<String, List<String>> coordinates = new HashMap<>();
    private static final Pattern MAVEN_RUN = Pattern.compile(
            "(?i)^\\s*RUN\\s+(?:--\\S+\\s+)*(?:\\./)?mvnw?\\s+");
    private static final Pattern SELECTOR = Pattern.compile("(?:^|\\s)(?:-pl|--projects)[=\\s]+(\\S+)");
    private static final Pattern ALSO_MAKE = Pattern.compile("(?:^|\\s)(?:-am|--also-make)(?:\\s|$)");

    MavenReactor(List<RepositoryIndex.AppView> views) {
        for (var view : views) {
            if (!view.hasFile("pom.xml")) continue;
            var pom = view.mavenPom();
            projects.put(view.appRoot(), pom);
            if (pom.coordinate() != null)
                coordinates.computeIfAbsent(pom.coordinate(), k -> new ArrayList<>()).add(view.appRoot());
            for (var child : pom.modules()) {
                if (child.contains("$")) continue;
                String module = SnapshotPaths.resolve(view.appRoot(), child);
                if (module.endsWith("/pom.xml")) module = SnapshotPaths.parent(module);
                if (aggregators.putIfAbsent(module, view.appRoot()) != null)
                    throw new PlanningException("BUILD_CONTEXT_AMBIGUOUS", "Multiple aggregators for " + module);
            }
        }
    }

    record Inputs(String reactor, List<String> modules, boolean reactorCommand) {
        boolean needsReactor() {
            return reactorCommand || !modules.isEmpty();
        }
    }

    Inputs inputs(String root, String dockerfile) {
        var pom = projects.get(root);
        if (pom == null) return new Inputs(root, List.of(), false);
        String reactor = reactorOf(root);
        var sources = new TreeSet<String>();
        var pending = new ArrayDeque<String>();
        pending.add(root);
        while (!pending.isEmpty()) {
            String next = pending.removeFirst();
            if (!sources.add(next)) continue;
            for (String id : projects.get(next).dependencies()) {
                if (id == null) continue;
                var matches = coordinates.getOrDefault(id, List.of()).stream()
                        .filter(path -> reactorOf(path).equals(reactor)).toList();
                if (matches.size() > 1)
                    throw new PlanningException("BUILD_CONTEXT_AMBIGUOUS", "Duplicate local Maven coordinates");
                pending.addAll(matches);
            }
        }
        sources.remove(root);
        if (!SnapshotPaths.contains(reactor, root))
            throw new PlanningException("BUILD_CONTEXT_AMBIGUOUS", "Maven parent is outside the application hierarchy");
        boolean command = usesReactor(dockerfile, root, reactor, pom);
        if (command && !validatedReactors.contains(reactor)) {
            for (var module : aggregators.entrySet()) {
                if (!SnapshotPaths.contains(reactor, module.getValue())) continue;
                if (!projects.containsKey(module.getKey()))
                    throw new PlanningException("MAVEN_MODULE_MISSING", "Missing module POM for " + module.getKey());
                if (!SnapshotPaths.contains(reactor, module.getKey()))
                    throw new PlanningException("BUILD_CONTEXT_INCOMPLETE", "Module outside reactor " + module.getKey());
            }
            validatedReactors.add(reactor);
        }
        return new Inputs(reactor, List.copyOf(sources), command);
    }

    private String reactorOf(String path) {
        var visited = new HashSet<String>();
        while (visited.add(path)) {
            String parent = aggregators.get(path);
            if (parent == null) {
                var pom = projects.get(path);
                if (pom.parent() == null || path.equals(".") || "".equals(pom.relativePath())) return path;
                String ref = pom.relativePath() == null ? "../pom.xml" : pom.relativePath();
                if (ref.contains("$")) return path;
                parent = SnapshotPaths.resolve(path, ref);
                if (parent.endsWith("/pom.xml") || parent.equals("pom.xml")) parent = SnapshotPaths.parent(parent);
                if (!projects.containsKey(parent) || !pom.parent().equals(projects.get(parent).coordinate())) return path;
            }
            path = parent;
        }
        throw new PlanningException("MAVEN_MODULE_CYCLE", "Cyclic Maven module hierarchy at " + path);
    }

    private boolean usesReactor(String content, String root, String reactor, MavenPom pom) {
        if (root.equals(reactor)) return false;
        String relative = reactor.equals(".") ? root : root.substring(reactor.length() + 1);
        for (String line : content.replace("\\\r\n", " ").replace("\\\n", " ").lines().toList()) {
            if (!MAVEN_RUN.matcher(line).find()
                    || !ALSO_MAKE.matcher(line).find()) continue;
            var selector = SELECTOR.matcher(line);
            if (!selector.find()) continue;
            for (String token : selector.group(1).split(",")) {
                if (token.equals(relative) || token.equals(pom.coordinate())
                        || (token.startsWith(":") && pom.coordinate() != null && pom.coordinate().endsWith(token)))
                    return true;
            }
        }
        return false;
    }
}
