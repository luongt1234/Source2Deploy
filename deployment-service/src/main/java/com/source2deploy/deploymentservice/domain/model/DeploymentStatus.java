package com.source2deploy.deploymentservice.domain.model;

public enum DeploymentStatus {
    PENDING,
    FETCHING_SOURCE,
    ANALYZING,
    BUILDING,
    /** Retained for reading historical V1 deployment rows. */
    PUSHING_IMAGE,
    PROVISIONING_INFRA,
    DEPLOYING,
    CANCEL_REQUESTED,
    COMPLETED,
    FAILED,
    CANCELLED;

    public boolean isTerminal() {
        return this == COMPLETED || this == FAILED || this == CANCELLED;
    }

    public boolean isCancelInProgressOrDone() {
        return this == CANCEL_REQUESTED || this == CANCELLED;
    }
}
