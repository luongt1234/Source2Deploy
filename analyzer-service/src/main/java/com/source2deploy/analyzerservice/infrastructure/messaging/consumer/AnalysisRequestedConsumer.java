package com.source2deploy.analyzerservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.analyzerservice.application.service.AnalysisApplicationService;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.analysis.AnalysisRequestedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Consumes {@code AnalysisRequestedEvent} commands from {@code analysis.events} with manual ack
 * (offset is only acknowledged after terminal DB commit + Kafka broker ack).
 */
@Component
public class AnalysisRequestedConsumer {

    private static final Logger log = LoggerFactory.getLogger(AnalysisRequestedConsumer.class);
    private static final Duration IN_PROGRESS_NACK_DELAY = Duration.ofSeconds(5);

    private final AnalysisApplicationService analysisService;
    private final ObjectMapper mapper;

    public AnalysisRequestedConsumer(AnalysisApplicationService analysisService, ObjectMapper mapper) {
        this.analysisService = analysisService;
        this.mapper = mapper;
    }

    @KafkaListener(
            topics = KafkaTopics.ANALYSIS_EVENTS,
            groupId = "analyzer-service-group",
            containerFactory = "analysisKafkaListenerContainerFactory"
    )
    public void handleAnalysisRequested(DomainEvent<?> event, Acknowledgment ack) {
        if (event == null || !"AnalysisRequestedEvent".equals(event.eventType())) {
            if (ack != null) {
                ack.acknowledge();
            }
            return;
        }
        if (event.payload() == null) {
            throw new IllegalArgumentException("AnalysisRequestedEvent payload must not be null");
        }

        AnalysisRequestedEvent payload = mapper.convertValue(event.payload(), AnalysisRequestedEvent.class);
        if (payload.deploymentId() == null || payload.projectId() == null) {
            throw new IllegalArgumentException("AnalysisRequestedEvent requires deploymentId and projectId");
        }

        log.info("Received AnalysisRequestedEvent deployment={} snapshot={} commandId={} executionId={} appRoot={}",
                payload.deploymentId(), payload.sourceSnapshotId(), payload.commandId(),
                payload.stageExecutionId(), payload.appRoot());

        AnalysisApplicationService.AnalysisExecutionResult outcome = analysisService.executePipelineAnalysis(
                new AnalysisApplicationService.PipelineAnalysisCommand(
                        payload.commandId(),
                        payload.deploymentId(),
                        payload.stageExecutionId(),
                        payload.projectId(),
                        payload.sourceSnapshotId(),
                        payload.repositoryUrl(),
                        payload.branch(),
                        payload.commitHash(),
                        payload.storagePath(),
                        payload.appRoot(), payload.archiveChecksum(), payload.sizeBytes()
                )
        );

        if (outcome.disposition() == AnalysisApplicationService.ExecutionDisposition.IN_PROGRESS_DEFER) {
            if (ack != null) {
                ack.nack(IN_PROGRESS_NACK_DELAY);
            }
            return;
        }

        if (ack != null) {
            ack.acknowledge();
        }
    }
}
