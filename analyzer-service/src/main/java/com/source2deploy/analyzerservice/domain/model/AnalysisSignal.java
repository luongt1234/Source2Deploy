package com.source2deploy.analyzerservice.domain.model;

/**
 * Individual evidence signal collected during static repository inspection.
 */
public record AnalysisSignal(
        String category,
        String name,
        String evidencePath,
        int weight,
        String detail
) {}
