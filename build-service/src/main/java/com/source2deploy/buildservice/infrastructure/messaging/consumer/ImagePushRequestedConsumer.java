package com.source2deploy.buildservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.buildservice.application.service.RegistryApplicationService;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.registry.ImagePushRequestedEvent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
        name = "build.mode",
        havingValue = "simulated")
public class ImagePushRequestedConsumer {

    private static final Logger log = LoggerFactory.getLogger(ImagePushRequestedConsumer.class);
    private final RegistryApplicationService service;

    private final ObjectMapper mapper;

    public ImagePushRequestedConsumer(RegistryApplicationService service, ObjectMapper mapper) {
        this.service = service;
        this.mapper = mapper;
    }

    @KafkaListener(topics = KafkaTopics.REGISTRY_EVENTS, groupId = "registry-service-group")
    public void handleImagePushRequested(DomainEvent<?> event) {
        if ("ImagePushRequestedEvent".equals(event.eventType()) && event.payload() != null) {
            ImagePushRequestedEvent payload =
                    mapper.convertValue(event.payload(), ImagePushRequestedEvent.class);
            log.info("Received ImagePushRequestedEvent for deployment: {}", payload.deploymentId());
            service.pushImage(
                    event.eventId(),
                    payload.deploymentId(),
                    payload.projectId(),
                    payload.repositoryName(),
                    payload.localImageTag());
        }
    }
}
