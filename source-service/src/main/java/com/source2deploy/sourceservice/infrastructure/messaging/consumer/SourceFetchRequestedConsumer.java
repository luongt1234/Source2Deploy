package com.source2deploy.sourceservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.source.SourceFetchRequestedEvent;
import com.source2deploy.sourceservice.application.service.SourceApplicationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class SourceFetchRequestedConsumer {

    private static final Logger log = LoggerFactory.getLogger(SourceFetchRequestedConsumer.class);

    private final SourceApplicationService sourceService;
    private final ObjectMapper mapper;

    public SourceFetchRequestedConsumer(SourceApplicationService sourceService, ObjectMapper mapper) {
        this.sourceService = sourceService;
        this.mapper = mapper;
    }

    @KafkaListener(topics = KafkaTopics.SOURCE_EVENTS, groupId = "source-service-group")
    public void handleSourceFetchRequested(DomainEvent<?> event) {
        if ("SourceFetchRequestedEvent".equals(event.eventType()) && event.payload() != null) {
            SourceFetchRequestedEvent payload = mapper.convertValue(event.payload(), SourceFetchRequestedEvent.class);
            log.info("Received SourceFetchRequestedEvent deploymentId={} commandId={}",
                    payload.deploymentId(), payload.commandId());
            sourceService.fetchForDeployment(
                    payload.commandId(),
                    payload.deploymentId(),
                    payload.stageExecutionId(),
                    payload.projectId(),
                    payload.repositoryUrl(),
                    payload.branch(),
                    payload.commitHash()
            );
        }
    }
}
