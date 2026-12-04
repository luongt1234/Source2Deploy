package com.source2deploy.buildservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.buildservice.application.service.BuildApplicationService;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.build.BuildRequestedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class BuildRequestedConsumer {

    private static final Logger log = LoggerFactory.getLogger(BuildRequestedConsumer.class);
    private final BuildApplicationService buildService;
    private final ObjectMapper mapper;

    public BuildRequestedConsumer(BuildApplicationService buildService, ObjectMapper mapper) {
        this.buildService = buildService;
        this.mapper = mapper;
    }

    @KafkaListener(topics = KafkaTopics.BUILD_EVENTS, groupId = "build-service-group")
    public void handleBuildRequested(DomainEvent<?> event) {
        if ("BuildRequestedEvent".equals(event.eventType()) && event.payload() != null) {
            BuildRequestedEvent payload = mapper.convertValue(event.payload(), BuildRequestedEvent.class);
            log.info("Received BuildRequestedEvent deployment={} buildJobId={} tool={} dockerfile={}",
                    payload.deploymentId(), payload.buildJobId(), payload.buildTool(), payload.dockerfilePath());
            buildService.triggerBuild(
                    payload.buildJobId(),
                    payload.deploymentId(),
                    payload.stageExecutionId(),
                    payload.projectId(),
                    payload.commitHash(),
                    payload.dockerfilePath(),
                    payload.buildTool()
            );
        }
    }
}
