package com.source2deploy.deploymentservice.application.dto;

import com.source2deploy.deploymentservice.domain.model.DeploymentStage;

import java.time.Instant;
import java.util.UUID;

public record DeploymentStageDto(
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
    public static DeploymentStageDto fromDomain(DeploymentStage stage) {
        return new DeploymentStageDto(
                stage.id(),
                stage.stageExecutionId(),
                stage.stageName(),
                stage.sequenceOrder(),
                stage.attempt(),
                stage.status(),
                stage.startedAt(),
                stage.completedAt(),
                stage.deadlineAt(),
                stage.errorCode(),
                stage.message()
        );
    }
}
