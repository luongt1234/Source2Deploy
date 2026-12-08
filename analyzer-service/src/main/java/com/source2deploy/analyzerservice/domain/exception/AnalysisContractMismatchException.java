package com.source2deploy.analyzerservice.domain.exception;

import com.source2deploy.common.exception.ConflictException;

public class AnalysisContractMismatchException extends ConflictException {
    public AnalysisContractMismatchException(String message) {
        super(message);
    }
}
