package com.source2deploy.analyzerservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.analyzerservice.application.service.AnalysisApplicationService;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.analysis.AnalysisRequestedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class DeploymentStartedConsumer {

    private static final Logger log = LoggerFactory.getLogger(DeploymentStartedConsumer.class);
    private final AnalysisApplicationService analysisService;
    private final ObjectMapper mapper;

    public DeploymentStartedConsumer(AnalysisApplicationService analysisService, ObjectMapper mapper) {
        this.analysisService = analysisService;
        this.mapper = mapper;
    }

    @KafkaListener(topics = KafkaTopics.ANALYSIS_EVENTS, groupId = "analyzer-service-group")
    public void handleAnalysisRequested(DomainEvent<?> event) {
        if ("AnalysisRequestedEvent".equals(event.eventType()) && event.payload() != null) {
            AnalysisRequestedEvent payload = mapper.convertValue(event.payload(), AnalysisRequestedEvent.class);
            log.info("Received AnalysisRequestedEvent deployment={} snapshot={} commandId={}",
                    payload.deploymentId(), payload.sourceSnapshotId(), payload.commandId());
            analysisService.analyze(
                    payload.commandId(),
                    payload.deploymentId(),
                    payload.stageExecutionId(),
                    payload.projectId(),
                    payload.sourceSnapshotId(),
                    payload.repositoryUrl()
            );
        }
    }
}
