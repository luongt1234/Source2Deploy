package com.source2deploy.event.manifest;

import com.fasterxml.jackson.annotation.JsonInclude;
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
        Readiness readiness, Map<String, String> configRefs,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<RuntimeLink> runtimeLinks,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, String> imageInputs) {

    public ServiceDefinition(String serviceKey, Kind kind, BuildPlanDto buildPlan, List<String> sourceModules,
                             List<String> buildDependsOn, List<String> readyAfter, Visibility visibility,
                             Readiness readiness, Map<String, String> configRefs, List<RuntimeLink> runtimeLinks) {
        this(serviceKey, kind, buildPlan, sourceModules, buildDependsOn, readyAfter, visibility,
                readiness, configRefs, runtimeLinks, Map.of());
    }

    public static void validateImageReference(String image) {
        if (!image.matches("[A-Za-z0-9.-]+(:[0-9]+)?(/[a-z0-9._-]+)+@sha256:[a-f0-9]{64}"))
            throw new IllegalArgumentException("Expected a digest-pinned image");
    }

    public static void validateImageArgument(String name) {
        if (name == null || !name.matches("S2D_IMAGE_[A-Z0-9_]{1,64}"))
            throw new IllegalArgumentException("Invalid image argument");
    }

    public ServiceDefinition(String serviceKey, Kind kind, BuildPlanDto buildPlan, List<String> sourceModules,
                             List<String> buildDependsOn, List<String> readyAfter, Visibility visibility,
                             Readiness readiness, Map<String, String> configRefs) {
        this(serviceKey, kind, buildPlan, sourceModules, buildDependsOn, readyAfter, visibility,
                readiness, configRefs, List.of());
    }

    /** Only a host or service name is retained. Credentials and raw environment values are excluded. */
    public record RuntimeLink(String target, String relation, String evidencePath, boolean requiredStart) {
        public RuntimeLink {
            if (target == null || !target.matches("[a-zA-Z0-9._:\\[\\]-]+")
                    || !Set.of("api", "database", "broker", "cache", "optional", "service_started",
                    "service_healthy", "service_completed_successfully").contains(relation))
                throw new IllegalArgumentException("Invalid runtime link");
            if (requiredStart) {
                validateKey(target);
                if (!relation.equals("service_started") && !relation.equals("service_completed_successfully"))
                    throw new IllegalArgumentException("Invalid start condition");
            }
            validatePath(evidencePath);
        }
    }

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
        runtimeLinks = runtimeLinks == null ? List.of() : List.copyOf(runtimeLinks);
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(visibility, "visibility");
        validatePlan(buildPlan);
        imageInputs = imageInputs == null ? Map.of() : Map.copyOf(imageInputs);
        if (!imageInputs.isEmpty() && buildPlan.mode() != BuildPlanMode.EXISTING_DOCKERFILE)
            throw new IllegalArgumentException("Image inputs require an existing Dockerfile");
        imageInputs.keySet().forEach(ServiceDefinition::validateImageArgument);
        imageInputs.values().forEach(ServiceDefinition::validateKey);
        sourceModules = List.copyOf(sourceModules);
        sourceModules.forEach(ServiceDefinition::validatePath);
        buildDependsOn = List.copyOf(buildDependsOn);
        readyAfter = List.copyOf(readyAfter);
        buildDependsOn.forEach(ServiceDefinition::validateKey);
        readyAfter.forEach(ServiceDefinition::validateKey);
        configRefs = Map.copyOf(configRefs);
        validateConfigRefs(configRefs);
    }

    public static void validateConfigRefs(Map<String, String> configRefs) {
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
                    case "JAVA_VERSION", "NODE_VERSION", "PYTHON_VERSION", "DOTNET_VERSION", "GO_VERSION" ->
                            value.matches("[0-9]+([.][0-9]+){0,2}");
                    case "PACKAGE_MANAGER" -> Set.of("npm", "yarn", "pnpm").contains(value);
                    default -> false;
                };
                if (!supported) throw new IllegalArgumentException("Invalid build argument");
            });
        }
    }
}
