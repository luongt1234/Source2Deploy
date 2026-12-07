package com.source2deploy.common.exception;

public class ConflictException extends BaseDomainException {
    public ConflictException(String message) {
        super(409, "CONFLICT", message);
    }

    public ConflictException(String errorCode, String message) {
        super(409, errorCode, message);
    }
}
