package com.source2deploy.deployservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.deployservice.application.service.DeployApplicationService;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.deploy.ApplicationDeployRequestedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class InfrastructureReadyConsumer {

    private static final Logger log = LoggerFactory.getLogger(InfrastructureReadyConsumer.class);
    private final DeployApplicationService service;
    private final ObjectMapper mapper;

    public InfrastructureReadyConsumer(DeployApplicationService service, ObjectMapper mapper) {
        this.service = service;
        this.mapper = mapper;
    }

    @KafkaListener(topics = KafkaTopics.DEPLOY_EVENTS, groupId = "deploy-service-group")
    public void handleApplicationDeployRequested(DomainEvent<?> event) {
        if ("ApplicationDeployRequestedEvent".equals(event.eventType()) && event.payload() != null) {
            ApplicationDeployRequestedEvent payload =
                    mapper.convertValue(event.payload(), ApplicationDeployRequestedEvent.class);
            log.info("Received ApplicationDeployRequestedEvent deployment={} image={} env={} commandId={}",
                    payload.deploymentId(), payload.imageUrl(), payload.environment(), payload.commandId());
            service.deploy(
                    payload.commandId(),
                    payload.deploymentId(),
                    payload.stageExecutionId(),
                    payload.projectId(),
                    payload.environment(),
                    payload.imageUrl(),
                    payload.ecsClusterArn(),
                    payload.targetGroupArn(),
                    payload.albDnsName()
            );
        }
    }
}
