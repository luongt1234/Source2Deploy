package com.source2deploy.sourceservice.infrastructure.persistence.repository;

import com.source2deploy.sourceservice.domain.model.SourceStatus;
import com.source2deploy.sourceservice.infrastructure.persistence.entity.SourceJpaEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface SpringDataSourceRepository extends JpaRepository<SourceJpaEntity, UUID> {
    List<SourceJpaEntity> findByProjectId(UUID projectId);
    Optional<SourceJpaEntity> findByDeploymentId(UUID deploymentId);
    Optional<SourceJpaEntity> findFirstByProjectIdAndCommitHashAndStatus(UUID projectId, String commitHash, SourceStatus status);
    List<SourceJpaEntity> findByStatusAndExpiresAtBefore(SourceStatus status, Instant cutoff);
}
