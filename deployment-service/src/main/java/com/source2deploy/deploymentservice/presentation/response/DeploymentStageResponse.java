package com.source2deploy.deploymentservice.presentation.response;

import com.source2deploy.deploymentservice.application.dto.DeploymentStageDto;

import java.time.Instant;
import java.util.UUID;

public record DeploymentStageResponse(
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
    public static DeploymentStageResponse fromDto(DeploymentStageDto dto) {
        return new DeploymentStageResponse(
                dto.id(),
                dto.stageExecutionId(),
                dto.stageName(),
                dto.sequenceOrder(),
                dto.attempt(),
                dto.status(),
                dto.startedAt(),
                dto.completedAt(),
                dto.deadlineAt(),
                dto.errorCode(),
                dto.message()
        );
    }
}
