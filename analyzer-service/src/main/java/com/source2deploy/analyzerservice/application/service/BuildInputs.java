package com.source2deploy.analyzerservice.application.service;

import com.source2deploy.event.manifest.ServiceDefinition;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;

/** A conservative upper bound on local inputs. Never infer COPY scope from a Maven dependency list. */
final class BuildInputs {
    private BuildInputs() {}

    static Map<String,String> fingerprints(Path root, Map<String,String> entries, List<ServiceDefinition> services) {
        if (entries.isEmpty()) return Map.of();
        var files = new TreeMap<>(entries);
        var result = new TreeMap<String,String>();
        var cache = new HashMap<String,String>();
        for (var service : services) {
            var plan = service.buildPlan();
            var dockerfile = plan.dockerfilePath();
            var context = plan.buildContext();
            if (!present(files,context) || (dockerfile!=null && !files.containsKey(dockerfile))
                    || service.sourceModules().stream().anyMatch(path -> !present(files,path))) continue;
            var paths = new TreeSet<String>();
            paths.addAll(service.sourceModules());
            paths.add(plan.appRoot());
            paths.add(resolve(context,".dockerignore"));
            if (dockerfile!=null) {
                paths.add(dockerfile);
                paths.add(dockerfile+".dockerignore");
            }
            var copies = dockerfile == null ? List.<String>of() : literalCopies(root.resolve(dockerfile));
            if (!copies.isEmpty()) copies.forEach(path -> paths.add(resolve(context,path)));
            else if (dockerfile==null || !files.containsKey(dockerfile+".dockerignore")
                    || !allowList(root.resolve(dockerfile), context, files, paths)) paths.add(context);

            var sha = digest();
            for (String path : paths) {
                put(sha,path);
                put(sha,cache.computeIfAbsent(path,key -> tree(files,key)));
            }
            result.put(service.serviceKey(),"v1:"+HexFormat.of().formatHex(sha.digest()));
        }
        return result;
    }

    private static String resolve(String context, String name) {
        return context.equals(".") ? name : context+"/"+name;
    }

    private static boolean present(TreeMap<String,String> files, String path) {
        if (path.equals(".") || files.containsKey(path)) return true;
        var next = files.ceilingKey(path+"/");
        return next!=null && next.startsWith(path+"/");
    }

    // A Dockerfile-specific file starting with ** excludes everything by default.
    // Count every exception even when a later exclusion would hide it. Unknown exceptions widen to full context.
    private static boolean allowList(Path recipe, String context, Map<String,String> files, Set<String> paths) {
        var ignore = Path.of(recipe+".dockerignore");
        try {
            if (Files.size(ignore)>65536 || Files.size(recipe)>65536) return false;
            // Custom frontends can read the context without applying Dockerfile ignore semantics.
            if (Files.readAllLines(recipe,UTF_8).stream().anyMatch(line ->
                    line.toLowerCase(Locale.ROOT).contains("syntax"))) return false;
            var rules = Files.readAllLines(ignore,UTF_8).stream().map(String::strip)
                    .filter(s -> !s.isEmpty() && !s.startsWith("#")).toList();
            if (rules.isEmpty() || !"**".equals(rules.getFirst())) return false;
            for (var rule : new LinkedHashSet<>(rules)) {
                if (!rule.startsWith("!")) continue;
                if (rule.equals("!**/pom.xml")) {
                    String prefix = context.equals(".") ? "" : context+"/";
                    for (var path : files.keySet()) {
                        if (path.startsWith(prefix) && (path.equals("pom.xml") || path.endsWith("/pom.xml")
                                || ("/"+path).contains("/pom.xml/"))) paths.add(path);
                    }
                } else {
                    String path = rule.substring(1);
                    if (path.length()>512 || Arrays.stream(path.split("/",-1))
                            .anyMatch(p -> !p.matches("[a-zA-Z0-9_.-]+") || p.equals(".") || p.equals(".."))) return false;
                    paths.add(resolve(context,path));
                }
            }
            return true;
        } catch (IOException invalid) {
            return false;
        }
    }

    // Only this closed subset can narrow a shared context. Base images can inject ONBUILD instructions.
    private static List<String> literalCopies(Path recipe) {
        try {
            if (Files.size(recipe)>65536) return List.of();
            var copies = new ArrayList<String>();
            boolean scratch = false;
            for (var line : Files.readAllLines(recipe,UTF_8)) {
                var step = line.strip();
                if (step.isEmpty()) continue;
                if (!scratch && step.equals("FROM scratch")) {
                    scratch = true;
                } else if (scratch && step.matches("COPY +[a-zA-Z0-9_./-]+ +[a-zA-Z0-9_./-]+")) {
                    var path = step.split(" +")[1].replaceFirst("/$","");
                    if (Arrays.stream(path.split("/",-1)).anyMatch(p -> p.isEmpty() || p.equals(".") || p.equals("..")))
                        return List.of();
                    copies.add(path);
                } else if (!step.matches("(EXPOSE|LABEL|CMD|ENTRYPOINT) +[a-zA-Z0-9_./=,: \"\\[\\]-]+")) {
                    return List.of();
                }
            }
            return copies;
        } catch (IOException ex) {
            return List.of();
        }
    }

    private static String tree(TreeMap<String,String> files,String path) {
        var sha = digest();
        var prefix = path.equals(".") ? "" : path+"/";
        if (files.containsKey(path)) put(sha,files.get(path));
        for (var file : files.tailMap(prefix).entrySet()) {
            if (!file.getKey().startsWith(prefix)) break;
            put(sha,file.getKey());
            put(sha,file.getValue());
        }
        return HexFormat.of().formatHex(sha.digest());
    }

    private static void put(MessageDigest digest,String value) {
        digest.update(value.getBytes(UTF_8));
        digest.update((byte)0);
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
