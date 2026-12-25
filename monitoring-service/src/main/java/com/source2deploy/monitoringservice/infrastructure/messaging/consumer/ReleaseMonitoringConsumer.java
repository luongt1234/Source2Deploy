package com.source2deploy.monitoringservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.build.ReleaseBuildProgressEvent;
import com.source2deploy.monitoringservice.application.service.MonitoringApplicationService;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class ReleaseMonitoringConsumer {
    private final MonitoringApplicationService service;
    private final ObjectMapper mapper;

    public ReleaseMonitoringConsumer(MonitoringApplicationService service, ObjectMapper mapper) {
        this.service = service;
        this.mapper = mapper;
    }

    @KafkaListener(topics = KafkaTopics.RELEASE_GROUP_EVENTS, groupId = "monitoring-release-builds")
    public void capture(DomainEvent<?> event) {
        if (event == null || event.eventId() == null || event.occurredAt() == null || event.version() != 1
                || !"ReleaseBuildProgressEvent".equals(event.eventType()) || event.payload() == null) return;
        ReleaseBuildProgressEvent progress;
        try {
            progress = mapper.convertValue(event.payload(), ReleaseBuildProgressEvent.class);
        } catch (IllegalArgumentException invalid) {
            // Invalid payloads may contain user-supplied free text. Never log them or the mapper exception.
            return;
        }
        if (progress.releaseGroupId().equals(event.correlationId()) && progress.deploymentId().equals(event.aggregateId()))
            service.recordProgress(event.eventId(), event.occurredAt(), progress);
    }
}
