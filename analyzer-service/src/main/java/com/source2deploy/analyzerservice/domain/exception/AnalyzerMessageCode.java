package com.source2deploy.analyzerservice.domain.exception;

import com.source2deploy.common.i18n.MessageCode;

public enum AnalyzerMessageCode implements MessageCode {
    ANALYSIS_JOB_NOT_FOUND("ANALYSIS_JOB_NOT_FOUND", "analyzer.error.job_not_found"),
    ANALYSIS_CONTRACT_MISMATCH("ANALYSIS_CONTRACT_MISMATCH", "analyzer.error.contract_mismatch"),
    FIELD_REQUIRED("ANALYZER_FIELD_REQUIRED", "analyzer.validation.field_required"),
    INVALID_UUID("ANALYZER_INVALID_UUID", "analyzer.validation.invalid_uuid"),
    EMPTY_REPOSITORY("EMPTY_REPOSITORY", "analyzer.error.empty_repository"),
    INVALID_APP_ROOT("INVALID_APP_ROOT", "analyzer.error.invalid_app_root"),
    AMBIGUOUS_PROJECT("AMBIGUOUS_PROJECT", "analyzer.error.ambiguous_project"),
    UNSUPPORTED_STACK("UNSUPPORTED_STACK", "analyzer.error.unsupported_stack"),
    INCOMPLETE_BUILD_CONFIG("INCOMPLETE_BUILD_CONFIG", "analyzer.error.incomplete_build_config");

    private final String code;
    private final String messageKey;

    AnalyzerMessageCode(String code, String messageKey) {
        this.code = code;
        this.messageKey = messageKey;
    }

    @Override
    public String code() {
        return code;
    }

    @Override
    public String messageKey() {
        return messageKey;
    }
}
