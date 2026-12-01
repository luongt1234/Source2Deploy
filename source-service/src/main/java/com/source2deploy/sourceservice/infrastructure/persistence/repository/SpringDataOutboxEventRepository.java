package com.source2deploy.sourceservice.infrastructure.persistence.repository;

import com.source2deploy.sourceservice.domain.model.OutboxStatus;
import com.source2deploy.sourceservice.infrastructure.persistence.entity.OutboxEventJpaEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface SpringDataOutboxEventRepository extends JpaRepository<OutboxEventJpaEntity, UUID> {
    List<OutboxEventJpaEntity> findTop50ByStatusOrderByCreatedAtAsc(OutboxStatus status);
}
