package com.source2deploy.projectservice.infrastructure.messaging.producer;

import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.projectservice.application.port.output.ProjectEventPublisherPort;
import com.source2deploy.projectservice.domain.model.Project;
import com.source2deploy.projectservice.infrastructure.messaging.outbox.ProjectOutboxStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Enqueues project lifecycle events into project_outbox_events inside the active DB transaction.
 */
@Component
public class KafkaProjectEventPublisher implements ProjectEventPublisherPort {

    private static final Logger log = LoggerFactory.getLogger(KafkaProjectEventPublisher.class);
    private final ProjectOutboxStore outbox;

    public KafkaProjectEventPublisher(ProjectOutboxStore outbox) {
        this.outbox = outbox;
    }

    @Override
    public void publishProjectCreated(Project project) {
        enqueue("ProjectCreatedEvent", project);
    }

    @Override
    public void publishProjectUpdated(Project project) {
        enqueue("ProjectUpdatedEvent", project);
    }

    @Override
    public void publishProjectArchived(Project project) {
        enqueue("ProjectArchivedEvent", project);
    }

    private void enqueue(String eventType, Project project) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("projectId", project.getId());
        payload.put("ownerSubject", project.getOwnerSubject());
        payload.put("name", project.getName());
        payload.put("repositoryUrl", project.getRepositoryUrl());
        payload.put("defaultBranch", project.getDefaultBranch());
        payload.put("status", project.getStatus().name());

        DomainEvent<Map<String, Object>> event = DomainEvent.of(
                eventType,
                project.getId(),
                project.getId(),
                payload
        );
        log.debug("Enqueuing {} for project {}", eventType, project.getId());
        outbox.enqueue(KafkaTopics.PROJECT_EVENTS, project.getId().toString(), event);
    }
}
