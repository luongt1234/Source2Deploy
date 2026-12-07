package com.source2deploy.common.exception;

public class UnauthorizedException extends BaseDomainException {
    public UnauthorizedException(String message) {
        super(401, "UNAUTHORIZED", message);
    }
}
