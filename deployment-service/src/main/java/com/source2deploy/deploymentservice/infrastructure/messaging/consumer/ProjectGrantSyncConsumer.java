package com.source2deploy.deploymentservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.deploymentservice.infrastructure.persistence.ProjectGrantSyncStore;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.project.ProjectGrantChangedEvent;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Consumes project.events from project-service and synchronizes repository grants into release_project_grants.
 */
@Component
public class ProjectGrantSyncConsumer {

    private final ProjectGrantSyncStore store;
    private final ObjectMapper mapper;

    public ProjectGrantSyncConsumer(ProjectGrantSyncStore store, ObjectMapper mapper) {
        this.store = store;
        this.mapper = mapper;
    }

    @KafkaListener(topics = KafkaTopics.PROJECT_EVENTS, groupId = "deployment-project-grants")
    public void receive(DomainEvent<?> event) {
        if (event == null || event.eventId() == null || event.version() != 1
                || !"ProjectGrantChangedEvent".equals(event.eventType()) || event.payload() == null) {
            return;
        }
        ProjectGrantChangedEvent payload;
        try {
            payload = mapper.convertValue(event.payload(), ProjectGrantChangedEvent.class);
        } catch (IllegalArgumentException invalid) {
            return;
        }
        if (payload == null || !payload.projectId().equals(event.aggregateId())) {
            return;
        }
        store.apply(event.eventId(), payload);
    }
}
