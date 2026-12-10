package com.source2deploy.analyzerservice.domain.exception;

import com.source2deploy.common.exception.ConflictException;

import java.util.UUID;

public class AnalysisContractMismatchException extends ConflictException {

    public AnalysisContractMismatchException(UUID commandId, String fieldName) {
        super(AnalyzerMessageCode.ANALYSIS_CONTRACT_MISMATCH, commandId, fieldName);
    }

    public AnalysisContractMismatchException(String message) {
        super(message);
    }
}
