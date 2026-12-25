package com.source2deploy.deploymentservice.infrastructure.messaging.producer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.deploymentservice.application.port.output.DeploymentOutboxPort;
import com.source2deploy.deploymentservice.infrastructure.persistence.entity.DeploymentOutboxEventJpaEntity;
import com.source2deploy.deploymentservice.infrastructure.persistence.repository.SpringDataDeploymentOutboxRepository;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.build.BuildCancelRequestedEvent;
import com.source2deploy.event.build.BuildRequestedEvent;
import com.source2deploy.event.manifest.ManifestAnalysisRequestedEvent;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Component
public class JpaDeploymentOutboxAdapter implements DeploymentOutboxPort {

    private final SpringDataDeploymentOutboxRepository repository;
    private final ObjectMapper objectMapper;

    public JpaDeploymentOutboxAdapter(SpringDataDeploymentOutboxRepository repository,
                                      ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    @Override
    public void enqueue(UUID commandId,
                        UUID deploymentId,
                        UUID stageExecutionId,
                        String topic,
                        String partitionKey,
                        String eventType,
                        Object payload) {
        UUID correlationId = deploymentId;
        UUID aggregateId = deploymentId;
        if (payload instanceof com.source2deploy.event.manifest.GroupRolloutControl control) {
            if (!KafkaTopics.GROUP_ROLLOUT_CONTROLS.equals(topic) || !"GroupRolloutControl".equals(eventType)
                    || !control.requestId().equals(commandId) || !control.releaseGroupId().toString().equals(partitionKey))
                throw new IllegalArgumentException("Invalid rollout control route or identity");
            aggregateId = correlationId = control.releaseGroupId();
        } else if (payload instanceof ManifestAnalysisRequestedEvent request) {
            var ref = request.analysis();
            if (!KafkaTopics.MANIFEST_ANALYSIS_EVENTS.equals(topic)
                    || !"ManifestAnalysisRequestedEvent".equals(eventType)
                    || !ref.commandId().equals(commandId)
                    || !ref.deploymentId().equals(deploymentId)
                    || !ref.stageExecutionId().equals(stageExecutionId)) {
                throw new IllegalArgumentException("Invalid manifest analysis route or identity");
            }
            correlationId = ref.releaseGroupId();
        } else if (payload instanceof BuildRequestedEvent build && build.group() != null) {
            if (!KafkaTopics.GROUP_BUILD_EVENTS.equals(topic) || !build.deploymentId().equals(deploymentId)
                    || !build.stageExecutionId().equals(stageExecutionId) || !"BuildRequestedEvent".equals(eventType))
                throw new IllegalArgumentException("Invalid group build route or identity");
            correlationId = build.group().releaseGroupId();
        } else if (payload instanceof BuildCancelRequestedEvent cancel && cancel.group() != null) {
            if (!KafkaTopics.GROUP_BUILD_EVENTS.equals(topic) || !cancel.deploymentId().equals(deploymentId)
                    || !cancel.stageExecutionId().equals(stageExecutionId) || !"BuildCancelRequestedEvent".equals(eventType))
                throw new IllegalArgumentException("Invalid group cancel route or identity");
            correlationId = cancel.group().releaseGroupId();
        } else if (KafkaTopics.RELEASE_GROUP_EVENTS.equals(topic) || KafkaTopics.GROUP_INFRASTRUCTURE_EVENTS.equals(topic)) {
            correlationId = UUID.fromString(partitionKey);
        }
        UUID stableEventId = commandId != null ? commandId : UUID.randomUUID();
        Instant now = Instant.now();
        DomainEvent<Object> envelope = new DomainEvent<>(
                stableEventId,
                eventType,
                aggregateId,
                correlationId,
                now,
                1,
                payload
        );
        try {
            String json = objectMapper.writeValueAsString(envelope);
            DeploymentOutboxEventJpaEntity entity = new DeploymentOutboxEventJpaEntity(
                    stableEventId,
                    deploymentId,
                    stageExecutionId,
                    topic,
                    partitionKey != null ? partitionKey : deploymentId.toString(),
                    eventType,
                    json,
                    DeploymentOutboxEventJpaEntity.STATUS_PENDING,
                    0,
                    now,
                    now
            );
            repository.save(entity);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize outbox payload for " + eventType, ex);
        }
    }

    @Override
    public int cancelPendingForDeployment(UUID deploymentId) {
        return repository.cancelPendingByDeploymentId(deploymentId);
    }

    @Override
    public boolean hasDispatchedCommand(UUID deploymentId) {
        return repository.existsByDeploymentIdAndStatusIn(
                deploymentId,
                List.of(
                        DeploymentOutboxEventJpaEntity.STATUS_CLAIMED,
                        DeploymentOutboxEventJpaEntity.STATUS_PUBLISHED
                )
        );
    }
}
