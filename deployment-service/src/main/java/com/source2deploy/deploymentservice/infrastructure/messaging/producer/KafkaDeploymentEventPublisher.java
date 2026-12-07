package com.source2deploy.deploymentservice.infrastructure.messaging.producer;

import com.source2deploy.deploymentservice.application.port.output.DeploymentEventPublisherPort;
import com.source2deploy.deploymentservice.application.port.output.DeploymentOutboxPort;
import com.source2deploy.deploymentservice.domain.model.Deployment;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.deployment.DeploymentCompletedEvent;
import com.source2deploy.event.deployment.DeploymentFailedEvent;
import com.source2deploy.event.deployment.DeploymentStartedEvent;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Component
public class KafkaDeploymentEventPublisher implements DeploymentEventPublisherPort {

    private final DeploymentOutboxPort outboxPort;

    public KafkaDeploymentEventPublisher(DeploymentOutboxPort outboxPort) {
        this.outboxPort = outboxPort;
    }

    @Override
    public void publishDeploymentStarted(Deployment deployment, Map<String, String> redactedEnvVars) {
        DeploymentStartedEvent payload = new DeploymentStartedEvent(
                deployment.getId(),
                deployment.getProjectId(),
                deployment.getRepositoryUrl(),
                deployment.getBranch(),
                deployment.getCommitHash(),
                redactedEnvVars,
                Instant.now()
        );
        outboxPort.enqueue(
                UUID.randomUUID(),
                deployment.getId(),
                null,
                KafkaTopics.DEPLOYMENT_EVENTS,
                deployment.getId().toString(),
                "DeploymentStartedEvent",
                payload
        );
    }

    @Override
    public void publishDeploymentCompleted(Deployment deployment) {
        DeploymentCompletedEvent payload = new DeploymentCompletedEvent(
                deployment.getId(),
                deployment.getProjectId(),
                deployment.getLiveUrl(),
                Instant.now()
        );
        outboxPort.enqueue(
                UUID.randomUUID(),
                deployment.getId(),
                null,
                KafkaTopics.DEPLOYMENT_EVENTS,
                deployment.getId().toString(),
                "DeploymentCompletedEvent",
                payload
        );
    }

    @Override
    public void publishDeploymentFailed(Deployment deployment, String failedStage, String reason) {
        DeploymentFailedEvent payload = new DeploymentFailedEvent(
                deployment.getId(),
                deployment.getProjectId(),
                failedStage,
                reason,
                Instant.now()
        );
        outboxPort.enqueue(
                UUID.randomUUID(),
                deployment.getId(),
                null,
                KafkaTopics.DEPLOYMENT_EVENTS,
                deployment.getId().toString(),
                "DeploymentFailedEvent",
                payload
        );
    }
}
