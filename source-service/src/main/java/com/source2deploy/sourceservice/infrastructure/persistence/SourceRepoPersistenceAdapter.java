package com.source2deploy.sourceservice.infrastructure.persistence;

import com.source2deploy.sourceservice.domain.model.SourceRepo;
import com.source2deploy.sourceservice.domain.repository.SourceRepoRepository;
import com.source2deploy.sourceservice.infrastructure.persistence.entity.SourceRepositoryJpaEntity;
import com.source2deploy.sourceservice.infrastructure.persistence.repository.SpringDataSourceRepoRepository;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

@Component
public class SourceRepoPersistenceAdapter implements SourceRepoRepository {

    private final SpringDataSourceRepoRepository springDataRepository;

    public SourceRepoPersistenceAdapter(SpringDataSourceRepoRepository springDataRepository) {
        this.springDataRepository = springDataRepository;
    }

    @Override
    public SourceRepo save(SourceRepo repo) {
        SourceRepositoryJpaEntity saved = springDataRepository.save(toEntity(repo));
        return toDomain(saved);
    }

    @Override
    public Optional<SourceRepo> findById(UUID id) {
        return springDataRepository.findById(id).map(this::toDomain);
    }

    @Override
    public Optional<SourceRepo> findByProjectId(UUID projectId) {
        return springDataRepository.findByProjectId(projectId).map(this::toDomain);
    }

    @Override
    public Optional<SourceRepo> findByRepositoryUrl(String repositoryUrl) {
        return springDataRepository.findByRepositoryUrl(repositoryUrl).map(this::toDomain);
    }

    private SourceRepositoryJpaEntity toEntity(SourceRepo domain) {
        return new SourceRepositoryJpaEntity(
                domain.getId(),
                domain.getProjectId(),
                domain.getProvider(),
                domain.getRepositoryUrl(),
                domain.getDefaultBranch(),
                domain.getGithubConnectionId(),
                domain.getMirrorPath(),
                domain.getLastSyncedCommit(),
                domain.getLastSyncedAt(),
                domain.isAutoSyncEnabled(),
                domain.getStatus(),
                domain.getCreatedAt(),
                domain.getUpdatedAt(),
                domain.getVersion()
        );
    }

    private SourceRepo toDomain(SourceRepositoryJpaEntity entity) {
        return new SourceRepo(
                entity.getId(),
                entity.getProjectId(),
                entity.getProvider(),
                entity.getRepositoryUrl(),
                entity.getDefaultBranch(),
                entity.getGithubConnectionId(),
                entity.getMirrorPath(),
                entity.getLastSyncedCommit(),
                entity.getLastSyncedAt(),
                entity.isAutoSyncEnabled(),
                entity.getStatus(),
                entity.getCreatedAt(),
                entity.getUpdatedAt(),
                entity.getVersion()
        );
    }
}
