package com.source2deploy.analyzerservice.domain.detector;

import com.source2deploy.analyzerservice.domain.model.BuildLayout.Link;
import com.source2deploy.analyzerservice.domain.model.PlanningException;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.net.URI;
import java.util.*;

import static com.source2deploy.analyzerservice.domain.detector.SnapshotPaths.*;

/** Static Compose subset. No interpolation, host environment lookup, file includes or commands. */
final class ComposeCatalog {
    private static final Set<String> FILES = Set.of("compose.yml", "compose.yaml",
            "docker-compose.yml", "docker-compose.yaml", "compose.override.yml", "compose.override.yaml",
            "docker-compose.override.yml", "docker-compose.override.yaml");
    record Entry(String key, String file, String context, String dockerfile, List<String> readyAfter,
                 List<Link> links, PlanningException problem) {}

    private final Map<String, List<Entry>> entries = new HashMap<>();

    ComposeCatalog(RepositoryIndex index, Set<String> roots) {
        var options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(32);
        var yaml = new Yaml(new SafeConstructor(options));
        for (String file : index.allFiles()) {
            if (!FILES.contains(name(file)) || ("/" + file).contains("/src/test/")) continue;
            try {
                String content = index.readText(file, RepositoryIndex.DEFAULT_MAX_FILE_READ_BYTES + 1).orElse("");
                if (content.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > RepositoryIndex.DEFAULT_MAX_FILE_READ_BYTES)
                    throw invalid(file);
                Object doc = yaml.load(content);
                if (!(doc instanceof Map<?, ?> map) || !(map.get("services") instanceof Map<?, ?> services))
                    throw invalid(file);
                for (var service : services.entrySet()) {
                    if (!(service.getKey() instanceof String key) || !(service.getValue() instanceof Map<?, ?> spec))
                        throw invalid(file);
                    if (!spec.containsKey("build")) continue;
                    readBuild(file, key, spec, services, roots);
                }
            } catch (YAMLException ex) {
                // YAML parser diagnostics may contain secrets.
                throw invalid(file);
            }
        }
        roots.addAll(entries.keySet());
    }

    private void readBuild(String file, String key, Map<?, ?> spec, Map<?, ?> services, Set<String> roots) {
        String dir = parent(file);
        String root = roots.stream().filter(r -> r.equals(join(dir, key))).findFirst().orElse(null);
        if (root == null) {
            var matching = roots.stream().filter(r -> name(r).equals(key)).toList();
            if (matching.size() == 1) root = matching.getFirst();
        }
        String context = null;
        String dockerfile = null;
        var waits = new ArrayList<String>();
        var links = new LinkedHashSet<Link>();
        PlanningException problem = null;
        try {
            dependencies(file, spec, services, waits, links);
            Object build = spec.get("build");
            if (!(build instanceof String || build instanceof Map)) throw invalid(file);
            Map<?, ?> config = build instanceof Map<?, ?> m ? m : Map.of();
            if (config.containsKey("additional_contexts")) {
                throw new PlanningException("UNSUPPORTED_BUILD_ARTIFACT", "Additional build inputs require a transfer adapter");
            }
            if (config.containsKey("dockerfile_inline")) throw invalid(file);
            String relative = build instanceof String s ? s : value(config, "context", ".");
            context = resolve(dir, relative);
            dockerfile = resolve(context, value(config, "dockerfile", "Dockerfile"));
            String owner = parent(dockerfile);
            if (name(owner).equals("docker")) owner = parent(owner);
            if (roots.contains(owner) && !owner.equals(".")) root = owner;
            if (root == null) root = roots.contains(context) ? context : owner;
        } catch (PlanningException ex) {
            problem = ex;
        }
        if (root == null) {
            if (roots.size() != 1) throw problem;
            root = roots.iterator().next();
        }
        entries.computeIfAbsent(root, k -> new ArrayList<>()).add(
                new Entry(key, file, context, dockerfile, List.copyOf(waits), List.copyOf(links), problem));
    }

    private static String join(String dir, String key) {
        return dir.equals(".") ? key : dir + "/" + key;
    }

    private static String value(Map<?, ?> map, String key, String fallback) {
        if (!map.containsKey(key)) return fallback;
        if (map.get(key) instanceof String value) return value;
        throw new PlanningException("COMPOSE_INVALID", "Expected a literal build path");
    }

    private static void dependencies(String file, Map<?, ?> spec, Map<?, ?> services,
                                     List<String> waits, Set<Link> links) {
        Object depends = spec.get("depends_on");
        var dependencies = new LinkedHashMap<String, Map<?, ?>>();
        if (depends instanceof List<?> names) {
            for (var dep : names) {
                if (!(dep instanceof String target)) throw invalid(file);
                dependencies.put(target, Map.of());
            }
        } else if (depends instanceof Map<?, ?> conditions) {
            conditions.forEach((k, v) -> {
                if (!(k instanceof String target) || !(v instanceof Map<?, ?> condition)) throw invalid(file);
                dependencies.put(target, condition);
            });
        } else if (depends != null) throw invalid(file);
        for (var dep : dependencies.entrySet()) {
            String target = dep.getKey();
            boolean required = !Boolean.FALSE.equals(dep.getValue().get("required"));
            String condition = value(dep.getValue(), "condition", "service_started");
            if (!(services.get(target) instanceof Map<?, ?> other)) {
                if (required) throw new PlanningException("DEPENDENCY_MISSING", "Unknown Compose dependency " + target);
                continue;
            }
            if (!Set.of("service_healthy", "service_started", "service_completed_successfully").contains(condition))
                throw invalid(file);
            if (required && condition.equals("service_healthy") && other.containsKey("build")) waits.add(target);
            links.add(new Link(target, required ? condition : "optional", file,
                    required && other.containsKey("build") && !condition.equals("service_healthy")));
        }
        Object env = spec.get("environment");
        if (env instanceof Map<?, ?> vars) vars.forEach((key, v) -> contact(file, String.valueOf(key), v, links));
        if (env instanceof List<?> vars) {
            for (var item : vars) {
                if (item instanceof String s && s.contains("="))
                    contact(file, s.substring(0, s.indexOf('=')), s.substring(s.indexOf('=') + 1), links);
            }
        }
    }

    private static void contact(String file, String key, Object value, Set<Link> links) {
        if (!(value instanceof String url) || url.contains("$")) return;
        if (key.endsWith("KAFKA_BOOTSTRAP_SERVERS")) {
            for (String server : url.split(",")) {
                if (server.trim().matches("[a-zA-Z0-9.-]+:[0-9]{1,5}"))
                    links.add(new Link(server.trim().split(":")[0], "broker", file, false));
            }
            return;
        }
        if (url.startsWith("jdbc:")) url = url.substring(5);
        if (!url.contains("://")) return;
        try {
            URI uri = URI.create(url);
            if (uri.getHost() != null && uri.getUserInfo() == null) {
                String relation = switch (uri.getScheme().toLowerCase(Locale.ROOT)) {
                    case "http", "https", "ws", "wss" -> "api";
                    case "postgresql", "mysql", "mongodb" -> "database";
                    case "redis", "rediss" -> "cache";
                    case "amqp", "amqps", "kafka" -> "broker";
                    default -> null;
                };
                if (relation != null) links.add(new Link(uri.getHost(), relation, file, false));
            }
        } catch (IllegalArgumentException ignored) {
            // Never retain a raw environment value.
        }
    }

    List<Entry> entries(String root) {
        return entries.getOrDefault(root, List.of());
    }

    private static PlanningException invalid(String file) {
        return new PlanningException("COMPOSE_INVALID", "Invalid or unsupported static Compose file: " + file);
    }
}
