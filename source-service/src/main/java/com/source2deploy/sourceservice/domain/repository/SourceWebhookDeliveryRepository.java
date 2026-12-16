package com.source2deploy.sourceservice.domain.repository;

import com.source2deploy.sourceservice.domain.model.SourceWebhookDelivery;

import java.util.Optional;

public interface SourceWebhookDeliveryRepository {
    SourceWebhookDelivery save(SourceWebhookDelivery delivery);
    Optional<SourceWebhookDelivery> findByDeliveryId(String deliveryId);
}
