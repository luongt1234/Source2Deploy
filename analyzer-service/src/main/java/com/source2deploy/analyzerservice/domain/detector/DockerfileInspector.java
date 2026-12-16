package com.source2deploy.analyzerservice.domain.detector;

import com.source2deploy.analyzerservice.domain.model.AnalysisSignal;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Inspects Dockerfile / docker/Dockerfile inside an appRoot to extract base image and runtime-stage EXPOSE port.
 */
public class DockerfileInspector {

    private static final Pattern FROM_PATTERN = Pattern.compile("^\\s*FROM\\s+(?:--platform=\\S+\\s+)?([^\\s]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern EXPOSE_PATTERN = Pattern.compile("^\\s*EXPOSE\\s+(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PORT_TOKEN = Pattern.compile("(\\d+)(?:/(?:tcp|udp))?", Pattern.CASE_INSENSITIVE);

    public Optional<DockerfileMetadata> inspect(RepositoryIndex.AppView view) {
        String appRelDockerfile = null;
        if (view.hasFile("Dockerfile")) {
            appRelDockerfile = "Dockerfile";
        } else if (view.hasFile("docker/Dockerfile")) {
            appRelDockerfile = "docker/Dockerfile";
        }
        if (appRelDockerfile == null) {
            return Optional.empty();
        }

        String repoRelPath = view.toRepoPath(appRelDockerfile);
        String content = view.readAppFile(appRelDockerfile).orElse("");

        String lastFrom = null;
        List<Integer> currentStagePorts = new ArrayList<>();
        List<Integer> allStagePorts = new ArrayList<>();

        for (String rawLine : content.split("\\R")) {
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            Matcher fromMatcher = FROM_PATTERN.matcher(line);
            if (fromMatcher.find()) {
                lastFrom = fromMatcher.group(1);
                currentStagePorts = new ArrayList<>();
                continue;
            }
            Matcher exposeMatcher = EXPOSE_PATTERN.matcher(line);
            if (exposeMatcher.find()) {
                Matcher tokenMatcher = PORT_TOKEN.matcher(exposeMatcher.group(1));
                while (tokenMatcher.find()) {
                    try {
                        int port = Integer.parseInt(tokenMatcher.group(1));
                        if (port >= 1 && port <= 65535) {
                            currentStagePorts.add(port);
                            allStagePorts.add(port);
                        }
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }

        List<AnalysisSignal> signals = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        signals.add(new AnalysisSignal("DOCKERFILE", "dockerfile_present", repoRelPath, 80,
                lastFrom != null ? "FROM " + lastFrom : "Dockerfile found"));

        List<Integer> effectivePorts = !currentStagePorts.isEmpty() ? currentStagePorts : allStagePorts;
        Integer exposedPort = null;
        if (!effectivePorts.isEmpty()) {
            exposedPort = effectivePorts.get(0);
            signals.add(new AnalysisSignal("DOCKERFILE", "dockerfile_expose", repoRelPath, 10,
                    "EXPOSE " + exposedPort));
            if (effectivePorts.size() > 1) {
                warnings.add("Multiple EXPOSE ports found in " + repoRelPath + " " + effectivePorts
                        + "; selected " + exposedPort);
            }
        }

        return Optional.of(new DockerfileMetadata(repoRelPath, lastFrom, exposedPort, signals, warnings));
    }

    public record DockerfileMetadata(
            String dockerfilePath,
            String baseImage,
            Integer exposedPort,
            List<AnalysisSignal> signals,
            List<String> warnings
    ) {}
}
