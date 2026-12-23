package com.source2deploy.event.manifest;

import com.source2deploy.event.analysis.BuildPlanDto;
import com.source2deploy.event.analysis.BuildPlanMode;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

public record ServiceDefinition(
        String serviceKey, Kind kind, BuildPlanDto buildPlan, List<String> sourceModules,
        List<String> buildDependsOn, List<String> readyAfter, Visibility visibility,
        Readiness readiness, Map<String, String> configRefs) {

    private static final Pattern SECRET_REF = Pattern.compile(
            "s2d-secret://[a-fA-F0-9]{8}-(?:[a-fA-F0-9]{4}-){3}[a-fA-F0-9]{12}/([A-Za-z_][A-Za-z0-9_]*)");

    public enum Kind { APPLICATION, WORKER, GATEWAY }
    public enum Visibility { INTERNAL, PUBLIC }

    public record Readiness(String path, int timeoutSeconds) {
        public Readiness {
            if (path == null || !path.startsWith("/") || path.startsWith("//") || timeoutSeconds < 1)
                throw new IllegalArgumentException("Invalid readiness check");
        }
    }

    public ServiceDefinition {
        validateKey(serviceKey);
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(visibility, "visibility");
        validatePlan(buildPlan);
        sourceModules = List.copyOf(sourceModules);
        sourceModules.forEach(ServiceDefinition::validatePath);
        buildDependsOn = List.copyOf(buildDependsOn);
        readyAfter = List.copyOf(readyAfter);
        buildDependsOn.forEach(ServiceDefinition::validateKey);
        readyAfter.forEach(ServiceDefinition::validateKey);
        configRefs = Map.copyOf(configRefs);
        configRefs.forEach((key, ref) -> {
            var match = SECRET_REF.matcher(ref);
            if (!match.matches() || !key.equals(match.group(1)))
                throw new IllegalArgumentException("Expected a configuration reference");
        });
    }

    public static void validateKey(String key) {
        if (key == null || !key.matches("[a-z0-9]+([._-][a-z0-9]+)*"))
            throw new IllegalArgumentException("Invalid serviceKey");
    }

    private static void validatePath(String path) {
        if (path == null || path.isBlank() || path.startsWith("/") || path.contains("\\")
                || path.contains(":") || path.chars().anyMatch(Character::isISOControl)
                || List.of(path.split("/", -1)).contains(".."))
            throw new IllegalArgumentException("Expected a snapshot-relative path");
    }

    public static void validatePlan(BuildPlanDto plan) {
        Objects.requireNonNull(plan, "buildPlan");
        if (plan.schemaVersion() != BuildPlanDto.CURRENT_SCHEMA_VERSION || plan.mode() == null
                || plan.targetPort() < 1 || plan.targetPort() > 65535)
            throw new IllegalArgumentException("Invalid build plan schema, mode or port");
        validatePath(plan.appRoot());
        validatePath(plan.buildContext());
        var config = plan.buildConfiguration();
        if (plan.mode() == BuildPlanMode.EXISTING_DOCKERFILE) {
            validatePath(plan.dockerfilePath());
            if (config != null) throw new IllegalArgumentException("Conflicting build instructions");
        } else {
            if (config == null || plan.dockerfilePath() != null || config.targetPort() != plan.targetPort()
                    || config.baseImage() == null || config.baseImage().isBlank()
                    || config.buildCommand() == null || config.buildCommand().isBlank()
                    || config.runCommand() == null || config.runCommand().isBlank())
                throw new IllegalArgumentException("Invalid generated configuration");
            config.buildArgs().forEach((key, value) -> {
                boolean supported = switch (key) {
                    case "JAVA_VERSION", "NODE_VERSION", "PYTHON_VERSION" -> value.matches("[0-9]+([.][0-9]+){0,2}");
                    case "PACKAGE_MANAGER" -> Set.of("npm", "yarn", "pnpm").contains(value);
                    default -> false;
                };
                if (!supported) throw new IllegalArgumentException("Invalid build argument");
            });
        }
    }
}
