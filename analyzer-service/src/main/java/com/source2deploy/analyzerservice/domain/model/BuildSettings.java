package com.source2deploy.analyzerservice.domain.model;

import java.util.List;

/** Confirmed paths are snapshot-relative. A null list keeps inference, an empty list clears it. */
public record BuildSettings(String buildContext, String dockerfilePath,
                            List<String> buildDependsOn, List<String> readyAfter) {
    public BuildSettings {
        buildDependsOn = buildDependsOn == null ? null : List.copyOf(buildDependsOn);
        readyAfter = readyAfter == null ? null : List.copyOf(readyAfter);
    }
}
