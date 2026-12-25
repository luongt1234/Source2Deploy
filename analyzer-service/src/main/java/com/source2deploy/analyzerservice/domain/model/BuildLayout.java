package com.source2deploy.analyzerservice.domain.model;

import java.util.List;

/** All paths are relative to the snapshot. Runtime contacts do not impose build order. */
public record BuildLayout(String serviceKey, String buildContext, String dockerfilePath,
                          List<String> sourceModules, List<String> buildDependsOn, List<String> readyAfter,
                          List<Link> links, String evidencePath, String origin, boolean dependenciesConfirmed) {
    public record Link(String target, String relation, String evidencePath, boolean requiredStart) {}

    public BuildLayout {
        sourceModules = List.copyOf(sourceModules);
        buildDependsOn = List.copyOf(buildDependsOn);
        readyAfter = List.copyOf(readyAfter);
        links = List.copyOf(links);
    }
}
