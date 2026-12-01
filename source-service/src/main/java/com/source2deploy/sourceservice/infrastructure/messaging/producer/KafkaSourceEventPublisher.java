package com.source2deploy.sourceservice.infrastructure.messaging.producer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.source.SourceFetchFailedEvent;
import com.source2deploy.event.source.SourceFetchedEvent;
import com.source2deploy.sourceservice.application.port.output.SourceEventPublisherPort;
import com.source2deploy.sourceservice.domain.model.OutboxStatus;
import com.source2deploy.sourceservice.domain.model.SourceSnapshot;
import com.source2deploy.sourceservice.infrastructure.persistence.entity.OutboxEventJpaEntity;
import com.source2deploy.sourceservice.infrastructure.persistence.repository.SpringDataOutboxEventRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

/**
 * Lưu sự kiện vào bảng outbox_events trong cùng transaction DB (Transactional Outbox Pattern),
 * sau đó {@link OutboxRelayScheduler} sẽ đẩy lên Kafka.
 */
@Component
public class KafkaSourceEventPublisher implements SourceEventPublisherPort {

    private static final String AGGREGATE_TYPE = "SourceSnapshot";

    private final SpringDataOutboxEventRepository outboxRepository;
    private final ObjectMapper objectMapper;

    public KafkaSourceEventPublisher(SpringDataOutboxEventRepository outboxRepository,
                                     ObjectMapper objectMapper) {
        this.outboxRepository = outboxRepository;
        this.objectMapper = objectMapper;
    }

    @Override
    public void publishSourceReady(SourceSnapshot snapshot) {
        SourceFetchedEvent payload = new SourceFetchedEvent(
                snapshot.getId(),
                snapshot.getDeploymentId(),
                snapshot.getProjectId(),
                snapshot.getRepositoryUrl(),
                snapshot.getBranch(),
                snapshot.getCommitHash(),
                snapshot.getStorageType() != null ? snapshot.getStorageType().name() : null,
                snapshot.getStoragePath(),
                snapshot.getArchiveChecksum(),
                snapshot.getSizeBytes(),
                snapshot.getFetchedAt()
        );
        UUID correlationId = snapshot.getCorrelationId() != null ? snapshot.getCorrelationId() : snapshot.getProjectId();
        DomainEvent<SourceFetchedEvent> event = DomainEvent.of(
                "SourceFetchedEvent",
                snapshot.getId(),
                correlationId,
                payload
        );
        saveOutbox(snapshot.getId(), "SourceFetchedEvent", event);
    }

    @Override
    public void publishSourceFailed(SourceSnapshot snapshot) {
        SourceFetchFailedEvent payload = new SourceFetchFailedEvent(
                snapshot.getId(),
                snapshot.getDeploymentId(),
                snapshot.getProjectId(),
                snapshot.getRepositoryUrl(),
                snapshot.getBranch(),
                snapshot.getErrorMessage(),
                Instant.now()
        );
        UUID correlationId = snapshot.getCorrelationId() != null ? snapshot.getCorrelationId() : snapshot.getProjectId();
        DomainEvent<SourceFetchFailedEvent> event = DomainEvent.of(
                "SourceFetchFailedEvent",
                snapshot.getId(),
                correlationId,
                payload
        );
        saveOutbox(snapshot.getId(), "SourceFetchFailedEvent", event);
    }

    private void saveOutbox(UUID aggregateId, String eventType, DomainEvent<?> event) {
        try {
            String json = objectMapper.writeValueAsString(event);
            OutboxEventJpaEntity entity = new OutboxEventJpaEntity(
                    event.eventId(),
                    AGGREGATE_TYPE,
                    aggregateId,
                    eventType,
                    KafkaTopics.SOURCE_EVENTS,
                    json,
                    OutboxStatus.PENDING,
                    0,
                    Instant.now(),
                    null
            );
            outboxRepository.save(entity);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize outbox event " + eventType, ex);
        }
    }
}
