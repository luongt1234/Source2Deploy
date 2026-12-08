package com.source2deploy.projectservice.domain.exception;

import com.source2deploy.common.i18n.MessageCode;

public enum ProjectMessageCode implements MessageCode {
    PROJECT_CREATED("PROJECT_CREATED", "project.created"),
    PROJECT_FETCHED("PROJECT_FETCHED", "project.fetched"),
    PROJECT_LIST_FETCHED("PROJECT_LIST_FETCHED", "project.list_fetched"),
    PROJECT_NOT_FOUND("PROJECT_NOT_FOUND", "project.error.not_found");

    private final String code;
    private final String messageKey;

    ProjectMessageCode(String code, String messageKey) {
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
