package com.source2deploy.common.i18n;

/**
 * Các mã thông điệp dùng chung cho toàn bộ microservice Source2Deploy.
 */
public enum CommonMessageCode implements MessageCode {
    SUCCESS("COMMON_SUCCESS", "common.success"),
    CREATED("COMMON_CREATED", "common.created"),
    UPDATED("COMMON_UPDATED", "common.updated"),
    DELETED("COMMON_DELETED", "common.deleted"),
    BAD_REQUEST("BAD_REQUEST", "common.error.bad_request"),
    VALIDATION_ERROR("VALIDATION_ERROR", "common.error.validation"),
    UNAUTHORIZED("UNAUTHORIZED", "common.error.unauthorized"),
    FORBIDDEN("FORBIDDEN", "common.error.forbidden"),
    NOT_FOUND("NOT_FOUND", "common.error.not_found"),
    RESOURCE_NOT_FOUND("NOT_FOUND", "common.error.resource_not_found"),
    CONFLICT("CONFLICT", "common.error.conflict"),
    INVALID_STATE("INVALID_STATE", "common.error.invalid_state"),
    INTERNAL_SERVER_ERROR("INTERNAL_SERVER_ERROR", "common.error.internal");

    private final String code;
    private final String messageKey;

    CommonMessageCode(String code, String messageKey) {
        this.code = code;
        this.messageKey = messageKey;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public String messageKey() {
        return messageKey;
    }
}
