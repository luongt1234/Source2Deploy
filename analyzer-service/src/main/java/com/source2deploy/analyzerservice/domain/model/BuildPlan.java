package com.source2deploy.analyzerservice.domain.model;

import java.util.UUID;

/**
 * Analyzer domain representation of a versioned build plan.
 */
public record BuildPlan(
        int schemaVersion,
        UUID sourceSnapshotId,
        String appRoot,
        String buildContext,
        Mode mode,
        String dockerfilePath,
        BuildConfiguration buildConfiguration,
        int targetPort
) {
    public static final int CURRENT_SCHEMA_VERSION = 1;

    public enum Mode {
        EXISTING_DOCKERFILE,
        GENERATED_CONFIG
    }

    public static BuildPlan existingDockerfile(UUID sourceSnapshotId,
                                               String appRoot,
                                               String buildContext,
                                               String dockerfilePath,
                                               int targetPort) {
        return new BuildPlan(
                CURRENT_SCHEMA_VERSION,
                sourceSnapshotId,
                normalizeRoot(appRoot),
                normalizeRoot(buildContext),
                Mode.EXISTING_DOCKERFILE,
                dockerfilePath,
                null,
                targetPort
        );
    }

    public static BuildPlan generatedConfig(UUID sourceSnapshotId,
                                            String appRoot,
                                            String buildContext,
                                            BuildConfiguration buildConfiguration,
                                            int targetPort) {
        return new BuildPlan(
                CURRENT_SCHEMA_VERSION,
                sourceSnapshotId,
                normalizeRoot(appRoot),
                normalizeRoot(buildContext),
                Mode.GENERATED_CONFIG,
                null,
                buildConfiguration,
                targetPort
        );
    }

    private static String normalizeRoot(String root) {
        if (root == null || root.isBlank() || "/".equals(root.trim())) {
            return ".";
        }
        String trimmed = root.trim().replace('\\', '/');
        while (trimmed.startsWith("./")) {
            trimmed = trimmed.substring(2);
        }
        while (trimmed.endsWith("/") && trimmed.length() > 1) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed.isEmpty() ? "." : trimmed;
    }
}
