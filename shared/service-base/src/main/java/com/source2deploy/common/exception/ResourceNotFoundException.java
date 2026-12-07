package com.source2deploy.common.exception;

public class ResourceNotFoundException extends BaseDomainException {
    public ResourceNotFoundException(String message) {
        super(404, "NOT_FOUND", message);
    }

    public ResourceNotFoundException(String resourceName, Object id) {
        super(404, "NOT_FOUND", resourceName + " not found with id: " + id);
    }
}
