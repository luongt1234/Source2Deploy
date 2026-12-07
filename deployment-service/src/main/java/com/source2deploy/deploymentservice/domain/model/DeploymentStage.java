package com.source2deploy.deploymentservice.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record DeploymentStage(
        UUID id,
        UUID stageExecutionId,
        String stageName,
        int sequenceOrder,
        int attempt,
        String status,
        Instant startedAt,
        Instant completedAt,
        Instant deadlineAt,
        String errorCode,
        String message
) {
    public static final String STAGE_SOURCE_FETCH = "SOURCE_FETCH";
    public static final String STAGE_SOURCE_ANALYSIS = "SOURCE_ANALYSIS";
    public static final String STAGE_CONTAINER_BUILD = "CONTAINER_BUILD";
    public static final String STAGE_INFRASTRUCTURE_PROVISIONING = "INFRASTRUCTURE_PROVISIONING";
    public static final String STAGE_APPLICATION_DEPLOYMENT = "APPLICATION_DEPLOYMENT";

    public static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_CANCELLED = "CANCELLED";
    public static final String STATUS_TIMED_OUT = "TIMED_OUT";

    public DeploymentStage(UUID id,
                           String stageName,
                           String status,
                           Instant startedAt,
                           Instant completedAt,
                           String message) {
        this(id, id, stageName, 1, 1, status, startedAt, completedAt, null, null, message);
    }

    public static DeploymentStage open(String stageName,
                                       int sequenceOrder,
                                       int attempt,
                                       Instant now,
                                       Instant deadlineAt) {
        Objects.requireNonNull(stageName, "Stage name must not be null");
        Instant ts = now != null ? now : Instant.now();
        return new DeploymentStage(
                UUID.randomUUID(),
                UUID.randomUUID(),
                stageName,
                sequenceOrder,
                attempt,
                STATUS_IN_PROGRESS,
                ts,
                null,
                deadlineAt,
                null,
                null
        );
    }

    public static DeploymentStage create(String stageName) {
        return open(stageName, 1, 1, Instant.now(), null);
    }

    public boolean isOpen() {
        return STATUS_IN_PROGRESS.equals(this.status);
    }

    public DeploymentStage complete(String message) {
        return complete(message, Instant.now());
    }

    public DeploymentStage complete(String message, Instant now) {
        Instant ts = now != null ? now : Instant.now();
        return new DeploymentStage(
                this.id, this.stageExecutionId, this.stageName, this.sequenceOrder, this.attempt,
                STATUS_COMPLETED, this.startedAt, ts, this.deadlineAt, null, message
        );
    }

    public DeploymentStage fail(String reason) {
        return fail(null, reason, Instant.now());
    }

    public DeploymentStage fail(String errorCode, String reason, Instant now) {
        Instant ts = now != null ? now : Instant.now();
        return new DeploymentStage(
                this.id, this.stageExecutionId, this.stageName, this.sequenceOrder, this.attempt,
                STATUS_FAILED, this.startedAt, ts, this.deadlineAt, errorCode, reason
        );
    }

    public DeploymentStage cancel(String reason, Instant now) {
        Instant ts = now != null ? now : Instant.now();
        return new DeploymentStage(
                this.id, this.stageExecutionId, this.stageName, this.sequenceOrder, this.attempt,
                STATUS_CANCELLED, this.startedAt, ts, this.deadlineAt, null, reason
        );
    }

    public DeploymentStage timeout(String reason, Instant now) {
        Instant ts = now != null ? now : Instant.now();
        return new DeploymentStage(
                this.id, this.stageExecutionId, this.stageName, this.sequenceOrder, this.attempt,
                STATUS_TIMED_OUT, this.startedAt, ts, this.deadlineAt, "STAGE_TIMEOUT", reason
        );
    }
}
