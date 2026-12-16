package com.source2deploy.sourceservice.domain.exception;

import com.source2deploy.common.i18n.MessageCode;

public enum SourceMessageCode implements MessageCode {
    SOURCE_FETCHED("SOURCE_FETCHED", "source.fetched"),
    SOURCE_FETCH_QUEUED("SOURCE_FETCH_QUEUED", "source.fetch_queued"),
    SOURCE_RETRIEVED("SOURCE_RETRIEVED", "source.retrieved"),
    SOURCE_LIST_RETRIEVED("SOURCE_LIST_RETRIEVED", "source.list_retrieved"),
    SOURCE_NOT_FOUND("SOURCE_NOT_FOUND", "source.error.not_found"),
    SOURCE_REPO_RETRIEVED("SOURCE_REPO_RETRIEVED", "source.repo.retrieved"),
    SOURCE_REPO_SAVED("SOURCE_REPO_SAVED", "source.repo.saved"),
    SOURCE_REPO_SYNC_UPDATED("SOURCE_REPO_SYNC_UPDATED", "source.repo.sync_updated"),
    WEBHOOK_ACCEPTED("SOURCE_WEBHOOK_ACCEPTED", "source.webhook.accepted"),
    WEBHOOK_DUPLICATE("SOURCE_WEBHOOK_DUPLICATE", "source.webhook.duplicate"),
    WEBHOOK_UNAUTHORIZED("SOURCE_WEBHOOK_UNAUTHORIZED", "source.webhook.unauthorized"),
    WEBHOOK_FAILED("SOURCE_WEBHOOK_FAILED", "source.webhook.failed");

    private final String code;
    private final String messageKey;

    SourceMessageCode(String code, String messageKey) {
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
