package com.source2deploy.analyzerservice.domain.model;

import java.util.List;

/**
 * Deployable application candidate discovered in a repository root or subdirectory.
 */
public record CandidateApplication(
        String appRoot,
        String language,
        String framework,
        int score,
        List<AnalysisSignal> signals
) {
    public CandidateApplication {
        signals = signals != null ? List.copyOf(signals) : List.of();
    }
}
