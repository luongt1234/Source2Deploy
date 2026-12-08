package com.source2deploy.event.analysis;

import java.util.Map;

public record BuildConfigurationDto(
        String baseImage,
        String buildCommand,
        String runCommand,
        int targetPort,
        Map<String, String> buildArgs
) {
    public BuildConfigurationDto {
        buildArgs = buildArgs != null ? Map.copyOf(buildArgs) : Map.of();
    }
}
