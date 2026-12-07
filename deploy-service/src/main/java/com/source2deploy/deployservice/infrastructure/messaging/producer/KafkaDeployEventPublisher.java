package com.source2deploy.deployservice.infrastructure.messaging.producer;

import com.source2deploy.deployservice.application.port.output.DeployEventPublisherPort;
import com.source2deploy.deployservice.domain.model.ApplicationRelease;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.deploy.ReleaseCompletedEvent;
import com.source2deploy.event.deploy.ReleaseFailedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

@Component
public class KafkaDeployEventPublisher implements DeployEventPublisherPort {

    private static final Logger log = LoggerFactory.getLogger(KafkaDeployEventPublisher.class);
    private final KafkaTemplate<String, Object> kafkaTemplate;

    public KafkaDeployEventPublisher(KafkaTemplate<String, Object> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    @Override
    public void publishDeploymentCompleted(ApplicationRelease release) {
        publishReleaseCompleted(release, null, "production");
    }

    @Override
    public void publishReleaseCompleted(ApplicationRelease release, UUID stageExecutionId, String environment) {
        ReleaseCompletedEvent payload = new ReleaseCompletedEvent(
                release.getId(),
                release.getDeploymentId(),
                stageExecutionId,
                release.getProjectId(),
                environment != null ? environment : "production",
                release.getImageUrl(),
                release.getLiveUrl(),
                Instant.now()
        );

        DomainEvent<ReleaseCompletedEvent> event = DomainEvent.of(
                "ReleaseCompletedEvent",
                release.getDeploymentId(),
                release.getDeploymentId(),
                payload
        );

        log.info("Publishing ReleaseCompletedEvent releaseId={} deployment={} executionId={}",
                release.getId(), release.getDeploymentId(), stageExecutionId);
        kafkaTemplate.send(KafkaTopics.DEPLOY_EVENTS, release.getDeploymentId().toString(), event);
    }

    @Override
    public void publishDeploymentFailed(ApplicationRelease release, String reason) {
        publishReleaseFailed(release, null, "RELEASE_FAILED", reason);
    }

    @Override
    public void publishReleaseFailed(ApplicationRelease release, UUID stageExecutionId,
                                     String errorCode, String reason) {
        ReleaseFailedEvent payload = new ReleaseFailedEvent(
                release.getId(),
                release.getDeploymentId(),
                stageExecutionId,
                release.getProjectId(),
                errorCode,
                reason,
                Instant.now()
        );

        DomainEvent<ReleaseFailedEvent> event = DomainEvent.of(
                "ReleaseFailedEvent",
                release.getDeploymentId(),
                release.getDeploymentId(),
                payload
        );

        log.info("Publishing ReleaseFailedEvent releaseId={} deployment={}", release.getId(), release.getDeploymentId());
        kafkaTemplate.send(KafkaTopics.DEPLOY_EVENTS, release.getDeploymentId().toString(), event);
    }
}
