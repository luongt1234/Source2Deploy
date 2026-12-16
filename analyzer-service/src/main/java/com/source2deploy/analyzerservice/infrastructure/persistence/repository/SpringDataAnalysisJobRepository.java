package com.source2deploy.analyzerservice.infrastructure.persistence.repository;

import com.source2deploy.analyzerservice.infrastructure.persistence.entity.AnalysisJobJpaEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface SpringDataAnalysisJobRepository extends JpaRepository<AnalysisJobJpaEntity, UUID> {

    Optional<AnalysisJobJpaEntity> findByDeploymentId(UUID deploymentId);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE AnalysisJobJpaEntity e
               SET e.status = 'ANALYZING',
                   e.ownerId = :ownerId,
                   e.claimToken = :claimToken,
                   e.leaseExpiresAt = :leaseExpiresAt,
                   e.updatedAt = :now
             WHERE e.id = :id
               AND e.status IN ('PENDING', 'ANALYZING')
               AND (e.leaseExpiresAt IS NULL OR e.leaseExpiresAt <= :now)
            """)
    int reclaimExpiredLease(@Param("id") UUID id,
                            @Param("ownerId") String ownerId,
                            @Param("claimToken") UUID claimToken,
                            @Param("leaseExpiresAt") Instant leaseExpiresAt,
                            @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            UPDATE AnalysisJobJpaEntity e
               SET e.leaseExpiresAt = :newLeaseExpiresAt,
                   e.updatedAt = :now
             WHERE e.id = :id
               AND e.status = 'ANALYZING'
               AND e.claimToken = :claimToken
            """)
    int renewLease(@Param("id") UUID id,
                   @Param("claimToken") UUID claimToken,
                   @Param("newLeaseExpiresAt") Instant newLeaseExpiresAt,
                   @Param("now") Instant now);
}
