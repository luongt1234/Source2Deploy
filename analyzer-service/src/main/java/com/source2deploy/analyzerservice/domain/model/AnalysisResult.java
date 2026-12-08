package com.source2deploy.analyzerservice.domain.model;

import java.util.List;

public record AnalysisResult(
        String detectedLanguage,
        String detectedFramework,
        String runtimeVersion,
        String buildTool,
        int port,
        String dockerfilePath,
        String appRoot,
        BuildPlan buildPlan,
        Integer confidenceScore,
        List<AnalysisSignal> signals,
        List<String> warnings,
        List<CandidateApplication> candidates
) {
    public AnalysisResult {
        signals = signals != null ? List.copyOf(signals) : List.of();
        warnings = warnings != null ? List.copyOf(warnings) : List.of();
        candidates = candidates != null ? List.copyOf(candidates) : List.of();
    }

    public AnalysisResult(
            String detectedLanguage,
            String detectedFramework,
            String runtimeVersion,
            String buildTool,
            int port,
            String dockerfilePath
    ) {
        this(detectedLanguage, detectedFramework, runtimeVersion, buildTool, port, dockerfilePath,
                ".", null, null, List.of(), List.of(), List.of());
    }
}
