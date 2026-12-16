package com.source2deploy.common.exception;

import com.source2deploy.common.i18n.CommonMessageCode;
import com.source2deploy.common.i18n.MessageCode;

public class ForbiddenException extends BaseDomainException {
    public ForbiddenException(String message) {
        super(403, CommonMessageCode.FORBIDDEN.code(), CommonMessageCode.FORBIDDEN.messageKey(), message, null);
    }

    public ForbiddenException(MessageCode messageCode, Object... args) {
        super(403, messageCode, args);
    }
}
