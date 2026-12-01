package com.source2deploy.sourceservice.infrastructure.persistence;

import com.source2deploy.sourceservice.domain.model.SourceFetchStep;
import com.source2deploy.sourceservice.domain.model.SourceSnapshot;
import com.source2deploy.sourceservice.domain.model.SourceStatus;
import com.source2deploy.sourceservice.domain.repository.SourceRepository;
import com.source2deploy.sourceservice.infrastructure.persistence.entity.SourceFetchStepJpaEntity;
import com.source2deploy.sourceservice.infrastructure.persistence.entity.SourceJpaEntity;
import com.source2deploy.sourceservice.infrastructure.persistence.repository.SpringDataSourceRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
public class SourcePersistenceAdapter implements SourceRepository {

    private final SpringDataSourceRepository springDataRepository;

    public SourcePersistenceAdapter(SpringDataSourceRepository springDataRepository) {
        this.springDataRepository = springDataRepository;
    }

    @Override
    public SourceSnapshot save(SourceSnapshot snapshot) {
        SourceJpaEntity entity = toEntity(snapshot);
        SourceJpaEntity saved = springDataRepository.save(entity);
        return toDomain(saved);
    }

    @Override
    public Optional<SourceSnapshot> findById(UUID id) {
        return springDataRepository.findById(id).map(this::toDomain);
    }

    @Override
    public List<SourceSnapshot> findByProjectId(UUID projectId) {
        return springDataRepository.findByProjectId(projectId)
                .stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    public Optional<SourceSnapshot> findByDeploymentId(UUID deploymentId) {
        return springDataRepository.findByDeploymentId(deploymentId).map(this::toDomain);
    }

    @Override
    public Optional<SourceSnapshot> findFirstByProjectIdAndCommitHashAndStatus(
            UUID projectId, String commitHash, SourceStatus status) {
        return springDataRepository.findFirstByProjectIdAndCommitHashAndStatus(projectId, commitHash, status)
                .map(this::toDomain);
    }

    @Override
    public List<SourceSnapshot> findByStatusAndExpiresAtBefore(SourceStatus status, Instant cutoff) {
        return springDataRepository.findByStatusAndExpiresAtBefore(status, cutoff)
                .stream()
                .map(this::toDomain)
                .toList();
    }

    private SourceJpaEntity toEntity(SourceSnapshot domain) {
        SourceJpaEntity entity = new SourceJpaEntity(
                domain.getId(),
                domain.getSourceRepositoryId(),
                domain.getProjectId(),
                domain.getDeploymentId(),
                domain.getCorrelationId(),
                domain.getProvider(),
                domain.getRepositoryUrl(),
                domain.getBranch(),
                domain.getCommitHash(),
                domain.getGithubConnectionId(),
                domain.getStatus(),
                domain.getStorageType(),
                domain.getStoragePath(),
                domain.getArchiveChecksum(),
                domain.getSizeBytes(),
                domain.getErrorMessage(),
                domain.getFetchedAt(),
                domain.getExpiresAt(),
                domain.getCreatedAt(),
                domain.getUpdatedAt(),
                domain.getVersion()
        );

        List<SourceFetchStepJpaEntity> stepEntities = domain.getSteps().stream()
                .map(step -> new SourceFetchStepJpaEntity(
                        step.getId(),
                        entity,
                        step.getStepName(),
                        step.getStatus(),
                        step.getStartedAt(),
                        step.getCompletedAt(),
                        step.getDurationMs(),
                        step.getMessage()
                ))
                .toList();
        entity.setSteps(new java.util.ArrayList<>(stepEntities));
        return entity;
    }

    private SourceSnapshot toDomain(SourceJpaEntity entity) {
        List<SourceFetchStep> steps = entity.getSteps().stream()
                .map(stepEntity -> new SourceFetchStep(
                        stepEntity.getId(),
                        entity.getId(),
                        stepEntity.getStepName(),
                        stepEntity.getStatus(),
                        stepEntity.getStartedAt(),
                        stepEntity.getCompletedAt(),
                        stepEntity.getDurationMs(),
                        stepEntity.getMessage()
                ))
                .toList();

        return new SourceSnapshot(
                entity.getId(),
                entity.getSourceRepositoryId(),
                entity.getProjectId(),
                entity.getDeploymentId(),
                entity.getCorrelationId(),
                entity.getProvider(),
                entity.getRepositoryUrl(),
                entity.getBranch(),
                entity.getCommitHash(),
                entity.getGithubConnectionId(),
                entity.getStatus(),
                entity.getStorageType(),
                entity.getStoragePath(),
                entity.getArchiveChecksum(),
                entity.getSizeBytes(),
                entity.getErrorMessage(),
                entity.getFetchedAt(),
                entity.getExpiresAt(),
                steps,
                entity.getCreatedAt(),
                entity.getUpdatedAt(),
                entity.getVersion()
        );
    }
}
