package com.source2deploy.deploymentservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.deploymentservice.application.service.ReleaseAnalysisWorkflow;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.manifest.ManifestAnalysisFailedEvent;
import com.source2deploy.event.manifest.ManifestProposedEvent;
import com.source2deploy.event.source.SourceFetchFailedEvent;
import com.source2deploy.event.source.SourceFetchedEvent;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class ReleaseEventConsumer {
    private final ReleaseAnalysisWorkflow workflow;
    private final ObjectMapper json;

    public ReleaseEventConsumer(ReleaseAnalysisWorkflow workflow, ObjectMapper json) {
        this.workflow = workflow;
        this.json = json;
    }

    @KafkaListener(topics = KafkaTopics.SOURCE_EVENTS, groupId = "deployment-release-groups")
    public void source(DomainEvent<?> event) {
        switch (event.eventType()) {
            case "SourceFetchedEvent" -> workflow.fetched(json.convertValue(event.payload(), SourceFetchedEvent.class));
            case "SourceFetchFailedEvent" -> workflow.failed(json.convertValue(event.payload(), SourceFetchFailedEvent.class));
            default -> { }
        }
    }

    @KafkaListener(topics = KafkaTopics.MANIFEST_ANALYSIS_EVENTS, groupId = "deployment-release-groups")
    public void manifest(DomainEvent<?> event) {
        switch (event.eventType()) {
            case "ManifestProposedEvent" -> workflow.proposed(json.convertValue(event.payload(), ManifestProposedEvent.class));
            case "ManifestAnalysisFailedEvent" -> workflow.failed(json.convertValue(event.payload(), ManifestAnalysisFailedEvent.class));
            default -> { }
        }
    }
}
