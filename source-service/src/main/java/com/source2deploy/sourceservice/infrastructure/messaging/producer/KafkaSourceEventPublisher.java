package com.source2deploy.sourceservice.infrastructure.messaging.producer;

import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.source.SourceFetchFailedEvent;
import com.source2deploy.event.source.SourceFetchedEvent;
import com.source2deploy.sourceservice.application.port.output.SourceEventPublisherPort;
import com.source2deploy.sourceservice.domain.model.SourceSnapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

@Component
public class KafkaSourceEventPublisher implements SourceEventPublisherPort {

    private static final Logger log = LoggerFactory.getLogger(KafkaSourceEventPublisher.class);
    private final KafkaTemplate<String, Object> kafkaTemplate;

    public KafkaSourceEventPublisher(KafkaTemplate<String, Object> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    @Override
    public void publishSourceReady(SourceSnapshot snapshot) {
        publishSourceReady(snapshot, null, null);
    }

    @Override
    public void publishSourceReady(SourceSnapshot snapshot, UUID deploymentId, UUID stageExecutionId) {
        SourceFetchedEvent payload = new SourceFetchedEvent(
                snapshot.getId(),
                deploymentId,
                stageExecutionId,
                snapshot.getProjectId(),
                snapshot.getRepositoryUrl(),
                snapshot.getBranch(),
                snapshot.getCommitHash() != null ? snapshot.getCommitHash() : "",
                snapshot.getStoragePath() != null ? snapshot.getStoragePath() : "",
                Instant.now()
        );
        UUID aggregateId = deploymentId != null ? deploymentId : snapshot.getId();
        DomainEvent<SourceFetchedEvent> event = DomainEvent.of(
                "SourceFetchedEvent",
                aggregateId,
                aggregateId,
                payload
        );

        log.info("Publishing SourceFetchedEvent for source={} deployment={}", snapshot.getId(), deploymentId);
        kafkaTemplate.send(KafkaTopics.SOURCE_EVENTS, aggregateId.toString(), event);
    }

    @Override
    public void publishSourceFailed(UUID snapshotId, UUID deploymentId, UUID stageExecutionId,
                                    UUID projectId, String errorCode, String reason) {
        SourceFetchFailedEvent payload = new SourceFetchFailedEvent(
                snapshotId,
                deploymentId,
                stageExecutionId,
                projectId,
                errorCode,
                reason,
                Instant.now()
        );
        UUID aggregateId = deploymentId != null ? deploymentId : snapshotId;
        DomainEvent<SourceFetchFailedEvent> event = DomainEvent.of(
                "SourceFetchFailedEvent",
                aggregateId,
                aggregateId,
                payload
        );

        log.info("Publishing SourceFetchFailedEvent for source={} deployment={}", snapshotId, deploymentId);
        kafkaTemplate.send(KafkaTopics.SOURCE_EVENTS, aggregateId.toString(), event);
    }
}
