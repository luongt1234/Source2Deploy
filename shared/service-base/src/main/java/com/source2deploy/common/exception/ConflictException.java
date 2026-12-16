package com.source2deploy.common.exception;

import com.source2deploy.common.i18n.CommonMessageCode;
import com.source2deploy.common.i18n.MessageCode;

public class ConflictException extends BaseDomainException {
    public ConflictException(String message) {
        super(409, CommonMessageCode.CONFLICT.code(), null, message, null);
    }

    public ConflictException(String errorCode, String message) {
        super(409, errorCode, null, message, null);
    }

    public ConflictException(MessageCode messageCode, Object... args) {
        super(409, messageCode, args);
    }
}
