package com.source2deploy.deploymentservice.infrastructure.persistence.repository;

import com.source2deploy.deploymentservice.infrastructure.persistence.entity.DeploymentInboxEventJpaEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface SpringDataDeploymentInboxRepository extends JpaRepository<DeploymentInboxEventJpaEntity, UUID> {
    boolean existsByConsumerNameAndEventId(String consumerName, UUID eventId);
}
