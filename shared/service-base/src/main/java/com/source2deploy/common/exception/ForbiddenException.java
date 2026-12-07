package com.source2deploy.common.exception;

public class ForbiddenException extends BaseDomainException {
    public ForbiddenException(String message) {
        super(403, "FORBIDDEN", message);
    }
}
