package com.source2deploy.sourceservice.infrastructure.persistence.repository;

import com.source2deploy.sourceservice.infrastructure.persistence.entity.SourceWebhookDeliveryJpaEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface SpringDataWebhookDeliveryRepository extends JpaRepository<SourceWebhookDeliveryJpaEntity, UUID> {
    Optional<SourceWebhookDeliveryJpaEntity> findByDeliveryId(String deliveryId);
}
