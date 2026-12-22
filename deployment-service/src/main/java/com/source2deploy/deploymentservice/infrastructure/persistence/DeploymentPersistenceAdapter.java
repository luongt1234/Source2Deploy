package com.source2deploy.deploymentservice.infrastructure.persistence;

import com.source2deploy.deploymentservice.domain.model.Deployment;
import com.source2deploy.deploymentservice.domain.model.DeploymentStage;
import com.source2deploy.deploymentservice.domain.model.DeploymentStatus;
import com.source2deploy.deploymentservice.domain.repository.DeploymentRepository;
import com.source2deploy.deploymentservice.infrastructure.persistence.entity.DeploymentJpaEntity;
import com.source2deploy.deploymentservice.infrastructure.persistence.entity.DeploymentStageJpaEntity;
import com.source2deploy.deploymentservice.infrastructure.persistence.repository.SpringDataDeploymentRepository;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
public class DeploymentPersistenceAdapter implements DeploymentRepository {

    private final SpringDataDeploymentRepository springDataRepository;

    public DeploymentPersistenceAdapter(SpringDataDeploymentRepository springDataRepository) {
        this.springDataRepository = springDataRepository;
    }

    @Override
    public Deployment save(Deployment domain) {
        DeploymentJpaEntity entity = new DeploymentJpaEntity(
                domain.getId(),
                domain.getProjectId(),
                domain.getRepositoryUrl(),
                domain.getBranch(),
                domain.getCommitHash(),
                domain.getEnvironment(),
                domain.getWorkflowVersion(),
                domain.getStatus(),
                domain.getLiveUrl(),
                domain.getSourceSnapshotId(),
                domain.getSourceStoragePath(),
                domain.getAnalysisJobId(),
                domain.getBuildTool(),
                domain.getDockerfilePath(),
                domain.getContainerPort(),
                domain.getBuildJobId(),
                domain.getImageRepository(),
                domain.getImageTag(),
                domain.getImageDigest(),
                domain.getEcsClusterArn(),
                domain.getTargetGroupArn(),
                domain.getAlbDnsName(),
                domain.getReleaseId(),
                domain.getErrorCode(),
                domain.getErrorMessage(),
                domain.getCompletedAt(),
                domain.getCreatedBy(),
                domain.getCreatedAt(),
                domain.getUpdatedAt(),
                domain.getVersion()
        );
        entity.setBuildPlanJson(domain.getBuildPlanJson());
        entity.setArchiveChecksum(domain.getArchiveChecksum());
        entity.setArchiveSize(domain.getArchiveSize());

        for (DeploymentStage stage : domain.getStages()) {
            DeploymentStageJpaEntity stageEntity = new DeploymentStageJpaEntity(
                    stage.id(),
                    entity,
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
            entity.getStages().add(stageEntity);
        }

        DeploymentJpaEntity saved = springDataRepository.save(entity);
        return toDomain(saved);
    }

    @Override
    public Optional<Deployment> findById(UUID id) {
        return springDataRepository.findById(id).map(this::toDomain);
    }

    @Override
    public List<Deployment> findByProjectId(UUID projectId) {
        return springDataRepository.findByProjectId(projectId).stream().map(this::toDomain).toList();
    }

    @Override
    public List<Deployment> findByStatusNotIn(Collection<DeploymentStatus> terminalStatuses) {
        return springDataRepository.findByStatusNotIn(terminalStatuses).stream().map(this::toDomain).toList();
    }

    private Deployment toDomain(DeploymentJpaEntity entity) {
        List<DeploymentStage> stages = entity.getStages().stream()
                .sorted(Comparator
                        .comparingInt(DeploymentStageJpaEntity::getSequenceOrder)
                        .thenComparingInt(DeploymentStageJpaEntity::getAttempt)
                        .thenComparing(DeploymentStageJpaEntity::getStartedAt))
                .map(s -> new DeploymentStage(
                        s.getId(),
                        s.getStageExecutionId(),
                        s.getStageName(),
                        s.getSequenceOrder(),
                        s.getAttempt(),
                        s.getStatus(),
                        s.getStartedAt(),
                        s.getCompletedAt(),
                        s.getDeadlineAt(),
                        s.getErrorCode(),
                        s.getMessage()
                ))
                .toList();

        Deployment deployment = new Deployment(
                entity.getId(),
                entity.getProjectId(),
                entity.getRepositoryUrl(),
                entity.getBranch(),
                entity.getCommitHash(),
                entity.getEnvironment(),
                entity.getWorkflowVersion(),
                entity.getStatus(),
                entity.getLiveUrl(),
                entity.getSourceSnapshotId(),
                entity.getSourceStoragePath(),
                entity.getAnalysisJobId(),
                entity.getBuildTool(),
                entity.getDockerfilePath(),
                entity.getContainerPort(),
                entity.getBuildJobId(),
                entity.getImageRepository(),
                entity.getImageTag(),
                entity.getImageDigest(),
                entity.getEcsClusterArn(),
                entity.getTargetGroupArn(),
                entity.getAlbDnsName(),
                entity.getReleaseId(),
                entity.getErrorCode(),
                entity.getErrorMessage(),
                entity.getCompletedAt(),
                entity.getCreatedBy(),
                stages,
                entity.getCreatedAt(),
                entity.getUpdatedAt(),
                entity.getVersion()
        );
        deployment.restoreBuildPlanJson(entity.getBuildPlanJson());
        deployment.snapshotIntegrity(entity.getArchiveChecksum(), entity.getArchiveSize());
        return deployment;
    }
}
