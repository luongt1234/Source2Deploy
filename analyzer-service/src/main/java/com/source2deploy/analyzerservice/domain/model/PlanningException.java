package com.source2deploy.analyzerservice.domain.model;

public final class PlanningException extends IllegalArgumentException {
    private final String code;

    public PlanningException(String code, String detail) {
        super(detail);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
