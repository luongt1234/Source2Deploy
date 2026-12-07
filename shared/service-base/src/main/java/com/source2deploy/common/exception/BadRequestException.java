package com.source2deploy.common.exception;

public class BadRequestException extends BaseDomainException {
    public BadRequestException(String message) {
        super(400, "BAD_REQUEST", message);
    }

    public BadRequestException(String errorCode, String message) {
        super(400, errorCode, message);
    }
}
