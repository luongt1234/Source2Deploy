package com.source2deploy.projectservice.domain.exception;

import com.source2deploy.common.exception.ResourceNotFoundException;

import java.util.UUID;

public class ProjectNotFoundException extends ResourceNotFoundException {

    public ProjectNotFoundException(UUID id) {
        super(ProjectMessageCode.PROJECT_NOT_FOUND, id);
    }

    public ProjectNotFoundException(String message) {
        super(message);
    }
}
