package com.source2deploy.analyzerservice.domain.model;

public enum AnalysisSourceType {
    PIPELINE,
    MANUAL;

    public static AnalysisSourceType fromString(String value) {
        if (value == null || value.isBlank()) {
            return PIPELINE;
        }
        return AnalysisSourceType.valueOf(value.trim().toUpperCase());
    }
}
