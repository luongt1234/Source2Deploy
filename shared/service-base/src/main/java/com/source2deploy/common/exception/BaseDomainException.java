package com.source2deploy.common.exception;

import com.source2deploy.common.i18n.MessageCode;

/**
 * Exception gốc cho toàn bộ lỗi nghiệp vụ trong các microservice Source2Deploy.
 * Tầng Domain chỉ mang {@code errorCode}, {@code messageKey} và {@code messageArgs} (pure Java);
 * tầng Presentation ({@link BaseGlobalExceptionHandler}) chịu trách nhiệm dịch theo Locale.
 */
public abstract class BaseDomainException extends RuntimeException {

    private final int httpStatus;
    private final String errorCode;
    private final String messageKey;
    private final Object[] messageArgs;

    protected BaseDomainException(int httpStatus, String errorCode, String message) {
        this(httpStatus, errorCode, null, message, null, (Object[]) null);
    }

    protected BaseDomainException(int httpStatus, String errorCode, String message, Throwable cause) {
        this(httpStatus, errorCode, null, message, cause, (Object[]) null);
    }

    protected BaseDomainException(int httpStatus, MessageCode messageCode, Object... messageArgs) {
        this(httpStatus,
                messageCode.code(),
                messageCode.messageKey(),
                messageCode.code(),
                null,
                messageArgs);
    }

    protected BaseDomainException(int httpStatus, MessageCode messageCode, Throwable cause, Object... messageArgs) {
        this(httpStatus,
                messageCode.code(),
                messageCode.messageKey(),
                messageCode.code(),
                cause,
                messageArgs);
    }

    protected BaseDomainException(int httpStatus,
                                  String errorCode,
                                  String messageKey,
                                  String defaultMessage,
                                  Throwable cause,
                                  Object... messageArgs) {
        super(defaultMessage, cause);
        this.httpStatus = httpStatus;
        this.errorCode = errorCode;
        this.messageKey = messageKey;
        this.messageArgs = messageArgs != null ? messageArgs.clone() : new Object[0];
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public String getMessageKey() {
        return messageKey;
    }

    public Object[] getMessageArgs() {
        return messageArgs.clone();
    }
}
