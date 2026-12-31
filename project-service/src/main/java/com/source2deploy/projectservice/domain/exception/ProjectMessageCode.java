package com.source2deploy.projectservice.domain.exception;

import com.source2deploy.common.i18n.MessageCode;

public enum ProjectMessageCode implements MessageCode {
    PROJECT_CREATED("PROJECT_CREATED", "project.created"),
    PROJECT_UPDATED("PROJECT_UPDATED", "project.updated"),
    PROJECT_ARCHIVED_SUCCESS("PROJECT_ARCHIVED_SUCCESS", "project.archived_success"),
    PROJECT_FETCHED("PROJECT_FETCHED", "project.fetched"),
    PROJECT_LIST_FETCHED("PROJECT_LIST_FETCHED", "project.list_fetched"),
    REPOSITORY_REGISTERED("REPOSITORY_REGISTERED", "project.repository.registered"),
    REPOSITORY_LIST_FETCHED("REPOSITORY_LIST_FETCHED", "project.repository.list_fetched"),
    GRANT_ASSIGNED("GRANT_ASSIGNED", "project.grant.assigned"),
    GRANT_LIST_FETCHED("GRANT_LIST_FETCHED", "project.grant.list_fetched"),
    GRANT_RESYNCED("GRANT_RESYNCED", "project.grant.resynced"),
    PROJECT_NOT_FOUND("PROJECT_NOT_FOUND", "project.error.not_found"),
    REPOSITORY_NOT_FOUND("REPOSITORY_NOT_FOUND", "project.error.repository_not_found"),
    PROJECT_FORBIDDEN("PROJECT_FORBIDDEN", "project.error.forbidden"),
    PROJECT_NAME_CONFLICT("PROJECT_NAME_CONFLICT", "project.error.name_conflict"),
    PROJECT_ARCHIVED("PROJECT_ARCHIVED", "project.error.archived"),
    REPOSITORY_CONFLICT("REPOSITORY_CONFLICT", "project.error.repository_conflict"),
    PRIMARY_REPOSITORY_PROTECTED("PRIMARY_REPOSITORY_PROTECTED", "project.error.primary_repository_protected");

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
