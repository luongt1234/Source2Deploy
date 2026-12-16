package com.source2deploy.sourceservice.infrastructure.messaging.producer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.sourceservice.domain.model.OutboxStatus;
import com.source2deploy.sourceservice.infrastructure.persistence.entity.OutboxEventJpaEntity;
import com.source2deploy.sourceservice.infrastructure.persistence.repository.SpringDataOutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * Worker định kỳ quét các sự kiện PENDING trong bảng outbox_events và đẩy lên Kafka.
 */
@Component
public class OutboxRelayScheduler {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayScheduler.class);
    private static final int MAX_RETRIES = 5;

    private final SpringDataOutboxEventRepository outboxRepository;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final ObjectMapper objectMapper;

    public OutboxRelayScheduler(SpringDataOutboxEventRepository outboxRepository,
                                KafkaTemplate<String, Object> kafkaTemplate,
                                ObjectMapper objectMapper) {
        this.outboxRepository = outboxRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
    }

    @Scheduled(fixedDelayString = "${source.outbox.poll-interval-ms:2000}")
    @Transactional
    public void relayPendingEvents() {
        List<OutboxEventJpaEntity> pending = outboxRepository.findTop50ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING);
        for (OutboxEventJpaEntity record : pending) {
            try {
                DomainEvent<?> event = objectMapper.readValue(record.getPayload(), DomainEvent.class);
                kafkaTemplate.send(record.getTopic(), record.getAggregateId().toString(), event).get();
                record.setStatus(OutboxStatus.PUBLISHED);
                record.setPublishedAt(Instant.now());
            } catch (Exception ex) {
                int retries = record.getRetryCount() + 1;
                record.setRetryCount(retries);
                if (retries >= MAX_RETRIES) {
                    record.setStatus(OutboxStatus.FAILED);
                    log.error("Outbox event {} permanently failed after {} retries", record.getId(), retries, ex);
                } else {
                    log.warn("Failed to relay outbox event {}, retry {}/{}", record.getId(), retries, MAX_RETRIES, ex);
                }
            }
        }
    }
}
