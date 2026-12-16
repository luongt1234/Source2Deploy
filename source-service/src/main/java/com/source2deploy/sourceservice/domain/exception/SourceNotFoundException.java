package com.source2deploy.sourceservice.domain.exception;

import com.source2deploy.common.exception.ResourceNotFoundException;

import java.util.UUID;

public class SourceNotFoundException extends ResourceNotFoundException {
    public SourceNotFoundException(UUID id) {
        super(SourceMessageCode.SOURCE_NOT_FOUND, id);
    }
}
