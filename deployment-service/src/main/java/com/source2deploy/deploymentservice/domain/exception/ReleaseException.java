package com.source2deploy.deploymentservice.domain.exception;

public final class ReleaseException extends RuntimeException {
    public enum Reason { NOT_FOUND, FORBIDDEN, CONFLICT }
    private final Reason reason;

    public ReleaseException(Reason reason, String code) {
        super(code);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
