package com.source2deploy.sourceservice.infrastructure.persistence;

import com.source2deploy.sourceservice.domain.model.SourceWebhookDelivery;
import com.source2deploy.sourceservice.domain.repository.SourceWebhookDeliveryRepository;
import com.source2deploy.sourceservice.infrastructure.persistence.entity.SourceWebhookDeliveryJpaEntity;
import com.source2deploy.sourceservice.infrastructure.persistence.repository.SpringDataWebhookDeliveryRepository;
import org.springframework.stereotype.Component;

import java.util.Optional;

@Component
public class SourceWebhookDeliveryPersistenceAdapter implements SourceWebhookDeliveryRepository {

    private final SpringDataWebhookDeliveryRepository springDataRepository;

    public SourceWebhookDeliveryPersistenceAdapter(SpringDataWebhookDeliveryRepository springDataRepository) {
        this.springDataRepository = springDataRepository;
    }

    @Override
    public SourceWebhookDelivery save(SourceWebhookDelivery delivery) {
        SourceWebhookDeliveryJpaEntity saved = springDataRepository.save(toEntity(delivery));
        return toDomain(saved);
    }

    @Override
    public Optional<SourceWebhookDelivery> findByDeliveryId(String deliveryId) {
        return springDataRepository.findByDeliveryId(deliveryId).map(this::toDomain);
    }

    private SourceWebhookDeliveryJpaEntity toEntity(SourceWebhookDelivery domain) {
        return new SourceWebhookDeliveryJpaEntity(
                domain.getId(),
                domain.getSourceRepositoryId(),
                domain.getDeliveryId(),
                domain.getProvider(),
                domain.getEventType(),
                domain.getRefBranch(),
                domain.getCommitHash(),
                domain.isSignatureValid(),
                domain.getProcessingStatus(),
                domain.getSnapshotId(),
                domain.getPayloadSummary(),
                domain.getErrorMessage(),
                domain.getReceivedAt()
        );
    }

    private SourceWebhookDelivery toDomain(SourceWebhookDeliveryJpaEntity entity) {
        return new SourceWebhookDelivery(
                entity.getId(),
                entity.getSourceRepositoryId(),
                entity.getDeliveryId(),
                entity.getProvider(),
                entity.getEventType(),
                entity.getRefBranch(),
                entity.getCommitHash(),
                entity.isSignatureValid(),
                entity.getProcessingStatus(),
                entity.getSnapshotId(),
                entity.getPayloadSummary(),
                entity.getErrorMessage(),
                entity.getReceivedAt()
        );
    }
}
