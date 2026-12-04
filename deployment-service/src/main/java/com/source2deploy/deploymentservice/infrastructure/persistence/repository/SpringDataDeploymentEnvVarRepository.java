package com.source2deploy.deploymentservice.infrastructure.persistence.repository;

import com.source2deploy.deploymentservice.infrastructure.persistence.entity.DeploymentEnvVarJpaEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface SpringDataDeploymentEnvVarRepository extends JpaRepository<DeploymentEnvVarJpaEntity, UUID> {
    List<DeploymentEnvVarJpaEntity> findByDeploymentId(UUID deploymentId);
}
