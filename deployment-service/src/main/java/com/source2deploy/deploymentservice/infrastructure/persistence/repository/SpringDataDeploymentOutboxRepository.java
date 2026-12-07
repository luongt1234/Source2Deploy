package com.source2deploy.deploymentservice.infrastructure.persistence.repository;

import com.source2deploy.deploymentservice.infrastructure.persistence.entity.DeploymentOutboxEventJpaEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface SpringDataDeploymentOutboxRepository extends JpaRepository<DeploymentOutboxEventJpaEntity, UUID> {

    @Query(value = """
            SELECT * FROM deployment_outbox_events
            WHERE (status = 'PENDING' AND next_retry_at <= :now)
               OR (status = 'CLAIMED' AND claim_expires_at < :now)
            ORDER BY created_at ASC
            LIMIT :batchSize
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<DeploymentOutboxEventJpaEntity> lockClaimableBatch(
            @Param("now") Instant now,
            @Param("batchSize") int batchSize
    );

    @Modifying
    @Query("""
            UPDATE DeploymentOutboxEventJpaEntity o
               SET o.status = 'CANCELLED'
             WHERE o.deploymentId = :deploymentId
               AND o.status = 'PENDING'
            """)
    int cancelPendingByDeploymentId(@Param("deploymentId") UUID deploymentId);

    boolean existsByDeploymentIdAndStatusIn(UUID deploymentId, List<String> statuses);

    List<DeploymentOutboxEventJpaEntity> findByDeploymentIdOrderByCreatedAtAsc(UUID deploymentId);

    Optional<DeploymentOutboxEventJpaEntity> findFirstByStatusOrderByCreatedAtAsc(String status);

    long countByStatus(String status);
}
