package com.source2deploy.analyzerservice.domain.exception;

import com.source2deploy.common.exception.ResourceNotFoundException;

import java.util.UUID;

public class AnalysisJobNotFoundException extends ResourceNotFoundException {
    public AnalysisJobNotFoundException(UUID id) {
        super(AnalyzerMessageCode.ANALYSIS_JOB_NOT_FOUND, id);
    }
}
