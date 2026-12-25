package com.source2deploy.analyzerservice.domain.detector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.analyzerservice.domain.model.AnalysisSignal;
import com.source2deploy.analyzerservice.domain.model.BuildConfiguration;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Signal-based detector for Node.js / TypeScript applications (Next.js, NestJS, Vite, Express, Node.js).
 */
public class NodeProjectDetector implements ProjectTypeDetector {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Pattern MAJOR_VERSION = Pattern.compile("(\\d{2})");

    @Override
    public String stackName() {
        return "Node.js";
    }

    @Override
    public Optional<StackDetection> detect(RepositoryIndex.AppView view) {
        List<AnalysisSignal> signals = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        int score = 0;
        JsonNode pkg = null;

        // 1. Config / Manifest signal (+40 max)
        if (view.hasFile("package.json")) {
            signals.add(new AnalysisSignal("CONFIG", "node_package_json", view.toRepoPath("package.json"), 40,
                    "Found package.json"));
            score += 40;
            pkg = parseJson(view.readAppFile("package.json").orElse(""));
        } else if (view.hasFile("tsconfig.json") || view.hasFile("pnpm-lock.yaml") || view.hasFile("yarn.lock")) {
            String marker = view.hasFile("tsconfig.json") ? "tsconfig.json"
                    : (view.hasFile("pnpm-lock.yaml") ? "pnpm-lock.yaml" : "yarn.lock");
            signals.add(new AnalysisSignal("CONFIG", "node_config", view.toRepoPath(marker), 40, "Found " + marker));
            score += 40;
        }

        // 2. Structure / source files (+20 max)
        List<String> jsFiles = view.filesWithExtension(".ts", ".tsx", ".js", ".jsx", ".mjs").stream()
                .filter(file -> !view.isTestSource(file)).toList();
        if (!jsFiles.isEmpty()) {
            signals.add(new AnalysisSignal("STRUCTURE", "node_source_tree", jsFiles.getFirst(), 20,
                    "Found " + jsFiles.size() + " JS/TS file(s)"));
            score += 20;
        }

        // 3. Entry point / start command (+40 max)
        String startScript = script(pkg, "start");
        String buildScript = script(pkg, "build");
        String mainField = pkg != null && pkg.hasNonNull("main") ? pkg.get("main").asText() : null;
        if (pkg != null && pkg.hasNonNull("bin")) {
            signals.add(new AnalysisSignal("MODULE", "node_cli", view.toRepoPath("package.json"), 0,
                    "Package provides a command-line executable"));
        }
        boolean exports = pkg != null && (pkg.hasNonNull("exports") || pkg.hasNonNull("types"));
        if (exports) {
            signals.add(new AnalysisSignal("MODULE", "node_library", view.toRepoPath("package.json"), 0,
                    "Package publishes module exports or type declarations"));
        }
        if (pkg != null && pkg.hasNonNull("workspaces") && startScript == null) {
            signals.add(new AnalysisSignal("MODULE", "node_workspace", view.toRepoPath("package.json"), 0,
                    "Workspace root without a start command"));
        }

        String entryEvidence = null;
        String entryDetail = null;
        if (startScript != null && !startScript.isBlank()) {
            entryEvidence = view.toRepoPath("package.json");
            entryDetail = "Found scripts.start";
        } else if (hasNextConfig(view) || view.hasFile("nest-cli.json") || hasViteConfig(view)) {
            entryEvidence = findFrameworkConfig(view);
            entryDetail = "Found framework config";
        } else if (!exports) {
            // "main" is also the entry point of a library. Require a runtime signal before running it.
            var candidates = mainField != null && !mainField.isBlank()
                    ? List.of(mainField) : List.of("server.js", "app.js", "index.js", "src/index.js");
            for (String candidate : candidates) {
                if (view.isTestSource(view.toRepoPath(candidate))) continue;
                var source = view.readAppFile(candidate);
                if (source.isPresent() && source.get().lines().anyMatch(line ->
                        !line.stripLeading().startsWith("//") && line.contains(".listen("))) {
                    entryEvidence = view.toRepoPath(candidate);
                    entryDetail = "Node server listens for connections";
                    mainField = candidate;
                    break;
                }
            }
        }
        if (entryEvidence != null) {
            signals.add(new AnalysisSignal("ENTRY_POINT", "node_entrypoint", entryEvidence, 40, entryDetail));
            score += 40;
        }

        if (score == 0) {
            return Optional.empty();
        }

        String packageManager = detectPackageManager(view, pkg);
        String framework = detectFramework(view, pkg);
        String nodeVersion = detectNodeVersion(view, pkg, warnings);
        int port = "Vite".equals(framework) ? 5173 : 3000;
        warnings.add("Using default " + framework + " port " + port);

        BuildConfiguration buildConfig = buildConfiguration(packageManager, framework, nodeVersion, port, startScript, buildScript, mainField);
        boolean deployable = entryEvidence != null;

        return Optional.of(new StackDetection(
                view.appRoot(),
                "Node.js",
                framework,
                nodeVersion,
                packageManager,
                port,
                score,
                deployable,
                buildConfig,
                signals,
                warnings
        ));
    }

    private String detectPackageManager(RepositoryIndex.AppView view, JsonNode pkg) {
        if (view.hasFile("pnpm-lock.yaml")) {
            return "pnpm";
        }
        if (view.hasFile("yarn.lock")) {
            return "yarn";
        }
        if (pkg != null && pkg.hasNonNull("packageManager")) {
            String pm = pkg.get("packageManager").asText().toLowerCase();
            if (pm.startsWith("pnpm")) return "pnpm";
            if (pm.startsWith("yarn")) return "yarn";
        }
        return "npm";
    }

    private String detectFramework(RepositoryIndex.AppView view, JsonNode pkg) {
        if (hasNextConfig(view) || hasDependency(pkg, "next")) {
            return "Next.js";
        }
        if (view.hasFile("nest-cli.json") || hasDependency(pkg, "@nestjs/core")) {
            return "NestJS";
        }
        if (hasViteConfig(view) || hasDependency(pkg, "vite")) {
            return "Vite";
        }
        if (hasDependency(pkg, "express")) {
            return "Express";
        }
        return "Node.js";
    }

    private String detectNodeVersion(RepositoryIndex.AppView view, JsonNode pkg, List<String> warnings) {
        Optional<String> nvmrc = view.readAppFile(".nvmrc");
        if (nvmrc.isPresent()) {
            Matcher m = MAJOR_VERSION.matcher(nvmrc.get());
            if (m.find()) {
                return m.group(1);
            }
        }
        if (pkg != null && pkg.has("engines") && pkg.get("engines").hasNonNull("node")) {
            Matcher m = MAJOR_VERSION.matcher(pkg.get("engines").get("node").asText());
            if (m.find()) {
                return m.group(1);
            }
        }
        warnings.add("Node.js version not pinned (.nvmrc / engines.node); defaulting to 20");
        return "20";
    }

    private BuildConfiguration buildConfiguration(String pm,
                                                  String framework,
                                                  String nodeVersion,
                                                  int port,
                                                  String startScript,
                                                  String buildScript,
                                                  String mainField) {
        String installCmd = switch (pm) {
            case "pnpm" -> "corepack enable && pnpm install --frozen-lockfile";
            case "yarn" -> "corepack enable && yarn install --frozen-lockfile";
            default -> "npm ci";
        };
        String runPrefix = switch (pm) {
            case "pnpm" -> "pnpm";
            case "yarn" -> "yarn";
            default -> "npm run";
        };

        String buildCmd = (buildScript != null && !buildScript.isBlank())
                ? installCmd + " && " + runPrefix + " build"
                : installCmd;

        String runCmd;
        if (startScript != null && !startScript.isBlank()) {
            runCmd = "npm".equals(pm) ? "npm start" : pm + " start";
        } else if ("Next.js".equals(framework)) {
            runCmd = "npm".equals(pm) ? "npm start" : pm + " start";
        } else if ("Vite".equals(framework) && buildScript != null && !buildScript.isBlank()) {
            runCmd = "npx serve -s dist -l " + port;
        } else if (mainField != null && !mainField.isBlank()) {
            runCmd = "node " + mainField;
        } else {
            return null; // Insufficient info for production start command (avoid dev server)
        }

        return new BuildConfiguration(
                "node:" + nodeVersion + "-alpine",
                buildCmd,
                runCmd,
                port,
                Map.of("NODE_VERSION", nodeVersion, "PACKAGE_MANAGER", pm)
        );
    }

    private boolean hasNextConfig(RepositoryIndex.AppView view) {
        return view.hasFile("next.config.js") || view.hasFile("next.config.mjs") || view.hasFile("next.config.ts");
    }

    private boolean hasViteConfig(RepositoryIndex.AppView view) {
        return view.hasFile("vite.config.js") || view.hasFile("vite.config.ts") || view.hasFile("vite.config.mjs");
    }

    private String findFrameworkConfig(RepositoryIndex.AppView view) {
        for (String f : List.of("next.config.ts", "next.config.mjs", "next.config.js",
                "nest-cli.json", "vite.config.ts", "vite.config.js", "vite.config.mjs")) {
            if (view.hasFile(f)) {
                return view.toRepoPath(f);
            }
        }
        return view.toRepoPath("package.json");
    }

    private boolean hasDependency(JsonNode pkg, String name) {
        if (pkg == null) return false;
        return (pkg.has("dependencies") && pkg.get("dependencies").has(name))
                || (pkg.has("devDependencies") && pkg.get("devDependencies").has(name));
    }

    private String script(JsonNode pkg, String name) {
        if (pkg != null && pkg.has("scripts") && pkg.get("scripts").hasNonNull(name)) {
            return pkg.get("scripts").get(name).asText();
        }
        return null;
    }

    private JsonNode parseJson(String text) {
        if (text == null || text.isBlank()) return null;
        try {
            return MAPPER.readTree(text);
        } catch (Exception ex) {
            return null;
        }
    }
}
