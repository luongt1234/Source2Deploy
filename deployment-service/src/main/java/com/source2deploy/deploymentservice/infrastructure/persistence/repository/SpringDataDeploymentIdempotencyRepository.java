package com.source2deploy.deploymentservice.infrastructure.persistence.repository;

import com.source2deploy.deploymentservice.infrastructure.persistence.entity.DeploymentIdempotencyJpaEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface SpringDataDeploymentIdempotencyRepository extends JpaRepository<DeploymentIdempotencyJpaEntity, UUID> {
    Optional<DeploymentIdempotencyJpaEntity> findByPrincipalIdAndProjectIdAndIdempotencyKey(
            String principalId, UUID projectId, String idempotencyKey);
}
