package com.source2deploy.sourceservice.presentation.response;

import com.source2deploy.sourceservice.application.dto.SourceRepoDto;
import com.source2deploy.sourceservice.domain.model.SourceProvider;
import com.source2deploy.sourceservice.domain.model.SourceRepositoryStatus;

import java.time.Instant;
import java.util.UUID;

public record SourceRepoResponse(
        UUID id,
        UUID projectId,
        SourceProvider provider,
        String repositoryUrl,
        String defaultBranch,
        UUID githubConnectionId,
        String lastSyncedCommit,
        Instant lastSyncedAt,
        boolean autoSyncEnabled,
        SourceRepositoryStatus status,
        Instant createdAt,
        Instant updatedAt
) {
    public static SourceRepoResponse fromDto(SourceRepoDto dto) {
        return new SourceRepoResponse(
                dto.id(),
                dto.projectId(),
                dto.provider(),
                dto.repositoryUrl(),
                dto.defaultBranch(),
                dto.githubConnectionId(),
                dto.lastSyncedCommit(),
                dto.lastSyncedAt(),
                dto.autoSyncEnabled(),
                dto.status(),
                dto.createdAt(),
                dto.updatedAt()
        );
    }
}
