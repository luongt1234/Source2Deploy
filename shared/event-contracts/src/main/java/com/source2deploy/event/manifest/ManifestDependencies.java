package com.source2deploy.event.manifest;

import java.util.*;

/** Validate each graph independently, including drafts received from other processes. */
public final class ManifestDependencies {
    private ManifestDependencies() {}

    public static Set<String> waits(ServiceDefinition service) {
        var targets = new LinkedHashSet<>(service.readyAfter());
        for (var link : service.runtimeLinks()) {
            if (link.requiredStart()) targets.add(link.target());
        }
        return targets;
    }

    static void validate(List<ServiceDefinition> services) {
        var build = new LinkedHashMap<String, Collection<String>>();
        var runtime = new LinkedHashMap<String, Collection<String>>();
        for (var service : services) {
            build.put(service.serviceKey(), service.buildDependsOn());
            runtime.put(service.serviceKey(), waits(service));
        }
        validateGraph("buildDependsOn", build);
        validateGraph("runtime", runtime);
        for (var service : services) {
            if (!Set.copyOf(service.buildDependsOn()).equals(Set.copyOf(service.imageInputs().values())))
                throw new IllegalArgumentException("UNSUPPORTED_BUILD_ARTIFACT: expected an explicit OCI image input");
        }
    }

    private record Frame(String key, Iterator<String> edges) {}

    private static void validateGraph(String name, Map<String, Collection<String>> graph) {
        var done = new HashSet<String>();
        var path = new LinkedHashSet<String>();
        var stack = new ArrayDeque<Frame>();
        for (String start : graph.keySet()) {
            if (done.contains(start)) continue;
            path.add(start);
            stack.push(new Frame(start, graph.get(start).iterator()));
            while (!stack.isEmpty()) {
                var frame = stack.peek();
                if (!frame.edges().hasNext()) {
                    done.add(frame.key());
                    path.remove(stack.pop().key());
                    continue;
                }
                String next = frame.edges().next();
                if (!graph.containsKey(next))
                    throw new IllegalArgumentException("Missing " + name + " dependency: " + frame.key() + " -> " + next);
                if (done.contains(next)) continue;
                if (!path.add(next)) {
                    var loop = path.stream().dropWhile(key -> !key.equals(next)).toList();
                    throw new IllegalArgumentException(name + " cycle: " + String.join(" -> ", loop) + " -> " + next);
                }
                stack.push(new Frame(next, graph.get(next).iterator()));
            }
        }
    }
}
