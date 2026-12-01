package com.source2deploy.sourceservice.presentation.response;

import com.source2deploy.sourceservice.application.dto.SourceDto;
import com.source2deploy.sourceservice.domain.model.FetchStepName;
import com.source2deploy.sourceservice.domain.model.FetchStepStatus;
import com.source2deploy.sourceservice.domain.model.SourceProvider;
import com.source2deploy.sourceservice.domain.model.SourceStatus;
import com.source2deploy.sourceservice.domain.model.StorageType;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record SourceResponse(
        UUID id,
        UUID sourceRepositoryId,
        UUID projectId,
        UUID deploymentId,
        SourceProvider provider,
        String repositoryUrl,
        String branch,
        String commitHash,
        SourceStatus status,
        StorageType storageType,
        String storagePath,
        String archiveChecksum,
        Long sizeBytes,
        String errorMessage,
        Instant fetchedAt,
        Instant expiresAt,
        List<FetchStepResponse> steps,
        Instant createdAt,
        Instant updatedAt
) {
    public record FetchStepResponse(
            UUID id,
            FetchStepName stepName,
            FetchStepStatus status,
            Instant startedAt,
            Instant completedAt,
            Long durationMs,
            String message
    ) {
        public static FetchStepResponse fromDto(SourceDto.FetchStepDto dto) {
            return new FetchStepResponse(
                    dto.id(),
                    dto.stepName(),
                    dto.status(),
                    dto.startedAt(),
                    dto.completedAt(),
                    dto.durationMs(),
                    dto.message()
            );
        }
    }

    public static SourceResponse fromDto(SourceDto dto) {
        List<FetchStepResponse> stepResponses = dto.steps() != null
                ? dto.steps().stream().map(FetchStepResponse::fromDto).toList()
                : List.of();
        return new SourceResponse(
                dto.id(),
                dto.sourceRepositoryId(),
                dto.projectId(),
                dto.deploymentId(),
                dto.provider(),
                dto.repositoryUrl(),
                dto.branch(),
                dto.commitHash(),
                dto.status(),
                dto.storageType(),
                dto.storagePath(),
                dto.archiveChecksum(),
                dto.sizeBytes(),
                dto.errorMessage(),
                dto.fetchedAt(),
                dto.expiresAt(),
                stepResponses,
                dto.createdAt(),
                dto.updatedAt()
        );
    }
}
