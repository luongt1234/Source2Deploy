package com.source2deploy.infrastructureservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.infrastructure.InfrastructureRequestedEvent;
import com.source2deploy.infrastructureservice.application.service.InfrastructureApplicationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class InfrastructureRequestedConsumer {

    private static final Logger log = LoggerFactory.getLogger(InfrastructureRequestedConsumer.class);
    private final InfrastructureApplicationService service;
    private final ObjectMapper mapper;

    public InfrastructureRequestedConsumer(InfrastructureApplicationService service, ObjectMapper mapper) {
        this.service = service;
        this.mapper = mapper;
    }

    @KafkaListener(topics = KafkaTopics.INFRASTRUCTURE_EVENTS, groupId = "infrastructure-service-group")
    public void handleInfrastructureRequested(DomainEvent<?> event) {
        if ("InfrastructureRequestedEvent".equals(event.eventType()) && event.payload() != null) {
            InfrastructureRequestedEvent payload = mapper.convertValue(event.payload(), InfrastructureRequestedEvent.class);
            log.info("Received InfrastructureRequestedEvent deployment={} env={} port={} commandId={}",
                    payload.deploymentId(), payload.environment(), payload.containerPort(), payload.commandId());
            service.provision(
                    payload.commandId(),
                    payload.deploymentId(),
                    payload.stageExecutionId(),
                    payload.projectId(),
                    payload.environment(),
                    payload.containerPort()
            );
        }
    }
}
