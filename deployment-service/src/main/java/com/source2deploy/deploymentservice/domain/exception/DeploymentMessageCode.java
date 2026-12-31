package com.source2deploy.deploymentservice.domain.exception;

import com.source2deploy.common.i18n.MessageCode;

public enum DeploymentMessageCode implements MessageCode {
    DEPLOYMENT_INITIATED("DEPLOYMENT_INITIATED", "deployment.initiated"),
    DEPLOYMENT_REPLAYED("DEPLOYMENT_REPLAYED", "deployment.replayed"),
    DEPLOYMENT_FETCHED("DEPLOYMENT_FETCHED", "deployment.fetched"),
    DEPLOYMENT_STAGES_FETCHED("DEPLOYMENT_STAGES_FETCHED", "deployment.stages_fetched"),
    DEPLOYMENT_CANCELLED("DEPLOYMENT_CANCELLED", "deployment.cancelled"),
    DEPLOYMENT_NOT_FOUND("DEPLOYMENT_NOT_FOUND", "deployment.error.not_found"),
    DEPLOYMENT_ALREADY_IN_PROGRESS("DEPLOYMENT_ALREADY_IN_PROGRESS", "deployment.error.already_in_progress");

    private final String code;
    private final String messageKey;

    DeploymentMessageCode(String code, String messageKey) {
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
