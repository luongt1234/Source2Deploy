package com.source2deploy.analyzerservice.domain.model;

import java.util.List;

/** Static classification only. No build instructions are issued by discovery. */
public record RepositoryComponent(
        String appRoot, Kind kind, int confidence, String reason,
        boolean requiresConfirmation, List<AnalysisSignal> signals) {

    public enum Kind { AGGREGATOR, APPLICATION, WORKER, LIBRARY, TEST, MIGRATION, TOOL, UNKNOWN }

    public RepositoryComponent {
        signals = List.copyOf(signals);
    }

    public boolean deployable() {
        return !requiresConfirmation && (kind == Kind.APPLICATION || kind == Kind.WORKER);
    }
}
