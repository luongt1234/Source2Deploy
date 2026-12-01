package com.source2deploy.sourceservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.deployment.DeploymentStartedEvent;
import com.source2deploy.sourceservice.application.command.FetchSourceCommand;
import com.source2deploy.sourceservice.application.port.input.FetchSourceUseCase;
import com.source2deploy.sourceservice.domain.model.SourceProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Lắng nghe DeploymentStartedEvent từ deployment-service để tự động clone/fetch mã nguồn
 * trước khi chuyển tiếp sang analyzer-service.
 */
@Component
public class DeploymentStartedConsumer {

    private static final Logger log = LoggerFactory.getLogger(DeploymentStartedConsumer.class);

    private final FetchSourceUseCase fetchSourceUseCase;
    private final ObjectMapper objectMapper;

    public DeploymentStartedConsumer(FetchSourceUseCase fetchSourceUseCase, ObjectMapper objectMapper) {
        this.fetchSourceUseCase = fetchSourceUseCase;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = KafkaTopics.DEPLOYMENT_EVENTS, groupId = "source-service-group")
    public void handleDeploymentEvents(DomainEvent<?> event) {
        if (!"DeploymentStartedEvent".equals(event.eventType()) || event.payload() == null) {
            return;
        }
        DeploymentStartedEvent payload = objectMapper.convertValue(event.payload(), DeploymentStartedEvent.class);
        log.info("Received DeploymentStartedEvent for deployment {} (project {})",
                payload.deploymentId(), payload.projectId());

        FetchSourceCommand command = new FetchSourceCommand(
                payload.projectId(),
                payload.deploymentId(),
                event.correlationId(),
                SourceProvider.GITHUB,
                payload.repositoryUrl(),
                payload.branch(),
                payload.commitHash(),
                null
        );
        fetchSourceUseCase.fetchSource(command);
    }
}
