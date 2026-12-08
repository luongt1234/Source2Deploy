package com.source2deploy.sourceservice.domain.exception;

import com.source2deploy.common.i18n.MessageCode;

public enum SourceMessageCode implements MessageCode {
    SOURCE_FETCHED("SOURCE_FETCHED", "source.fetched"),
    SOURCE_RETRIEVED("SOURCE_RETRIEVED", "source.retrieved"),
    SOURCE_LIST_RETRIEVED("SOURCE_LIST_RETRIEVED", "source.list_retrieved"),
    SOURCE_NOT_FOUND("SOURCE_NOT_FOUND", "source.error.not_found");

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
