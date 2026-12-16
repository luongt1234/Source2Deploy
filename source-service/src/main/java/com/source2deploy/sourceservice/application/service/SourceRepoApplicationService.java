package com.source2deploy.sourceservice.application.service;

import com.source2deploy.sourceservice.application.dto.SourceRepoDto;
import com.source2deploy.sourceservice.application.port.input.ManageSourceRepoUseCase;
import com.source2deploy.sourceservice.domain.exception.SourceNotFoundException;
import com.source2deploy.sourceservice.domain.model.SourceProvider;
import com.source2deploy.sourceservice.domain.model.SourceRepo;
import com.source2deploy.sourceservice.domain.repository.SourceRepoRepository;

import java.util.UUID;

/**
 * Pure Application Service - Quản lý cấu hình repository nguồn và chính sách auto-sync theo Project.
 */
public class SourceRepoApplicationService implements ManageSourceRepoUseCase {

    private final SourceRepoRepository sourceRepoRepository;

    public SourceRepoApplicationService(SourceRepoRepository sourceRepoRepository) {
        this.sourceRepoRepository = sourceRepoRepository;
    }

    @Override
    public SourceRepoDto registerOrUpdate(UUID projectId,
                                          SourceProvider provider,
                                          String repositoryUrl,
                                          String defaultBranch,
                                          UUID githubConnectionId,
                                          boolean autoSyncEnabled) {
        SourceRepo repo = sourceRepoRepository.findByProjectId(projectId)
                .map(existing -> {
                    existing.updateSettings(repositoryUrl, defaultBranch, githubConnectionId, autoSyncEnabled);
                    return existing;
                })
                .orElseGet(() -> SourceRepo.register(
                        projectId,
                        provider != null ? provider : SourceProvider.GITHUB,
                        repositoryUrl,
                        defaultBranch,
                        githubConnectionId,
                        autoSyncEnabled
                ));
        return SourceRepoDto.fromDomain(sourceRepoRepository.save(repo));
    }

    @Override
    public SourceRepoDto getByProjectId(UUID projectId) {
        return sourceRepoRepository.findByProjectId(projectId)
                .map(SourceRepoDto::fromDomain)
                .orElseThrow(() -> new SourceNotFoundException(projectId));
    }

    @Override
    public SourceRepoDto updateSyncSettings(UUID projectId,
                                            String defaultBranch,
                                            UUID githubConnectionId,
                                            boolean autoSyncEnabled) {
        SourceRepo repo = sourceRepoRepository.findByProjectId(projectId)
                .orElseThrow(() -> new SourceNotFoundException(projectId));
        repo.updateSettings(null, defaultBranch, githubConnectionId, autoSyncEnabled);
        return SourceRepoDto.fromDomain(sourceRepoRepository.save(repo));
    }
}
