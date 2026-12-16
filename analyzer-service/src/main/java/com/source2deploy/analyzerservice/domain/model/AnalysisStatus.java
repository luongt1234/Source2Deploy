package com.source2deploy.analyzerservice.domain.model;

public enum AnalysisStatus {
    PENDING,
    ANALYZING,
    COMPLETED,
    FAILED;

    public boolean isTerminal() {
        return this == COMPLETED || this == FAILED;
    }

    public static AnalysisStatus fromString(String value) {
        if (value == null || value.isBlank()) {
            return PENDING;
        }
        return AnalysisStatus.valueOf(value.trim().toUpperCase());
    }
}
