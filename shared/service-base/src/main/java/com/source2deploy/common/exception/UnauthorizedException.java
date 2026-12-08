package com.source2deploy.common.exception;

import com.source2deploy.common.i18n.CommonMessageCode;
import com.source2deploy.common.i18n.MessageCode;

public class UnauthorizedException extends BaseDomainException {
    public UnauthorizedException(String message) {
        super(401, CommonMessageCode.UNAUTHORIZED.code(), CommonMessageCode.UNAUTHORIZED.messageKey(), message, null);
    }

    public UnauthorizedException(MessageCode messageCode, Object... args) {
        super(401, messageCode, args);
    }
}
