package com.source2deploy.sourceservice.application.dto;

import com.source2deploy.sourceservice.domain.model.FetchStepName;
import com.source2deploy.sourceservice.domain.model.FetchStepStatus;
import com.source2deploy.sourceservice.domain.model.SourceFetchStep;
import com.source2deploy.sourceservice.domain.model.SourceProvider;
import com.source2deploy.sourceservice.domain.model.SourceSnapshot;
import com.source2deploy.sourceservice.domain.model.SourceStatus;
import com.source2deploy.sourceservice.domain.model.StorageType;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record SourceDto(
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
        List<FetchStepDto> steps,
        Instant createdAt,
        Instant updatedAt
) {
    public record FetchStepDto(
            UUID id,
            FetchStepName stepName,
            FetchStepStatus status,
            Instant startedAt,
            Instant completedAt,
            Long durationMs,
            String message
    ) {
        public static FetchStepDto fromDomain(SourceFetchStep step) {
            return new FetchStepDto(
                    step.getId(),
                    step.getStepName(),
                    step.getStatus(),
                    step.getStartedAt(),
                    step.getCompletedAt(),
                    step.getDurationMs(),
                    step.getMessage()
            );
        }
    }

    public static SourceDto fromDomain(SourceSnapshot snapshot) {
        List<FetchStepDto> stepDtos = snapshot.getSteps().stream()
                .map(FetchStepDto::fromDomain)
                .toList();
        return new SourceDto(
                snapshot.getId(),
                snapshot.getSourceRepositoryId(),
                snapshot.getProjectId(),
                snapshot.getDeploymentId(),
                snapshot.getProvider(),
                snapshot.getRepositoryUrl(),
                snapshot.getBranch(),
                snapshot.getCommitHash(),
                snapshot.getStatus(),
                snapshot.getStorageType(),
                snapshot.getStoragePath(),
                snapshot.getArchiveChecksum(),
                snapshot.getSizeBytes(),
                snapshot.getErrorMessage(),
                snapshot.getFetchedAt(),
                snapshot.getExpiresAt(),
                stepDtos,
                snapshot.getCreatedAt(),
                snapshot.getUpdatedAt()
        );
    }
}
