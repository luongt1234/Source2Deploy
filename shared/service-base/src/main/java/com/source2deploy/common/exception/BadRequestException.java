package com.source2deploy.common.exception;

import com.source2deploy.common.i18n.CommonMessageCode;
import com.source2deploy.common.i18n.MessageCode;

public class BadRequestException extends BaseDomainException {
    public BadRequestException(String message) {
        super(400, CommonMessageCode.BAD_REQUEST.code(), null, message, null);
    }

    public BadRequestException(String errorCode, String message) {
        super(400, errorCode, null, message, null);
    }

    public BadRequestException(MessageCode messageCode, Object... args) {
        super(400, messageCode, args);
    }
}
