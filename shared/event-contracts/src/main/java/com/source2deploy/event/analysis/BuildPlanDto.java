package com.source2deploy.event.analysis;

import java.util.UUID;

/**
 * Versioned build plan contract produced by analyzer-service and forwarded through
 * deployment-service to build-service.
 */
public record BuildPlanDto(
        int schemaVersion,
        UUID sourceSnapshotId,
        String appRoot,
        String buildContext,
        BuildPlanMode mode,
        String dockerfilePath,
        BuildConfigurationDto buildConfiguration,
        int targetPort
) {
    public static final int CURRENT_SCHEMA_VERSION = 1;

    public static BuildPlanDto existingDockerfile(UUID sourceSnapshotId,
                                                  String appRoot,
                                                  String buildContext,
                                                  String dockerfilePath,
                                                  int targetPort) {
        return new BuildPlanDto(
                CURRENT_SCHEMA_VERSION,
                sourceSnapshotId,
                appRoot,
                buildContext,
                BuildPlanMode.EXISTING_DOCKERFILE,
                dockerfilePath,
                null,
                targetPort
        );
    }

    public static BuildPlanDto generatedConfig(UUID sourceSnapshotId,
                                               String appRoot,
                                               String buildContext,
                                               BuildConfigurationDto buildConfiguration,
                                               int targetPort) {
        return new BuildPlanDto(
                CURRENT_SCHEMA_VERSION,
                sourceSnapshotId,
                appRoot,
                buildContext,
                BuildPlanMode.GENERATED_CONFIG,
                null,
                buildConfiguration,
                targetPort
        );
    }
}
