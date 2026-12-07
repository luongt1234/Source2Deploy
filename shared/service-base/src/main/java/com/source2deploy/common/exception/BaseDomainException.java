package com.source2deploy.common.exception;

/**
 * Exception gốc cho toàn bộ lỗi nghiệp vụ trong các microservice Source2Deploy.
 */
public abstract class BaseDomainException extends RuntimeException {

    private final int httpStatus;
    private final String errorCode;

    protected BaseDomainException(int httpStatus, String errorCode, String message) {
        super(message);
        this.httpStatus = httpStatus;
        this.errorCode = errorCode;
    }

    protected BaseDomainException(int httpStatus, String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.httpStatus = httpStatus;
        this.errorCode = errorCode;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
