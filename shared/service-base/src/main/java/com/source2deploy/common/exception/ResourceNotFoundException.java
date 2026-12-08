package com.source2deploy.common.exception;

import com.source2deploy.common.i18n.CommonMessageCode;
import com.source2deploy.common.i18n.MessageCode;

public class ResourceNotFoundException extends BaseDomainException {
    public ResourceNotFoundException(String message) {
        super(404, CommonMessageCode.NOT_FOUND.code(), CommonMessageCode.NOT_FOUND.messageKey(), message, null);
    }

    public ResourceNotFoundException(String resourceName, Object id) {
        super(404, CommonMessageCode.RESOURCE_NOT_FOUND.code(), CommonMessageCode.RESOURCE_NOT_FOUND.messageKey(),
                resourceName + " not found with id: " + id, null, resourceName, id);
    }

    public ResourceNotFoundException(MessageCode messageCode, Object... args) {
        super(404, messageCode, args);
    }
}
