package com.source2deploy.sourceservice.application.dto;

import com.source2deploy.sourceservice.domain.model.SourceProvider;
import com.source2deploy.sourceservice.domain.model.SourceRepo;
import com.source2deploy.sourceservice.domain.model.SourceRepositoryStatus;

import java.time.Instant;
import java.util.UUID;

public record SourceRepoDto(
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
    public static SourceRepoDto fromDomain(SourceRepo repo) {
        return new SourceRepoDto(
                repo.getId(),
                repo.getProjectId(),
                repo.getProvider(),
                repo.getRepositoryUrl(),
                repo.getDefaultBranch(),
                repo.getGithubConnectionId(),
                repo.getLastSyncedCommit(),
                repo.getLastSyncedAt(),
                repo.isAutoSyncEnabled(),
                repo.getStatus(),
                repo.getCreatedAt(),
                repo.getUpdatedAt()
        );
    }
}
