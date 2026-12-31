package com.source2deploy.projectservice.infrastructure.messaging.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Writes project domain events to project_outbox_events inside the caller's database transaction.
 */
@Component
public class ProjectOutboxStore {

    private final JdbcTemplate db;
    private final ObjectMapper objectMapper;

    public ProjectOutboxStore(JdbcTemplate db, ObjectMapper objectMapper) {
        this.db = db;
        this.objectMapper = objectMapper;
    }

    public void enqueue(String topic, String partitionKey, DomainEvent<?> event) {
        String serialized;
        try {
            serialized = objectMapper.writeValueAsString(event);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize project outbox event " + event.eventType(), ex);
        }
        UUID id = event.eventId() != null ? event.eventId() : UUID.randomUUID();
        db.update("""
                INSERT INTO project_outbox_events (id, aggregate_id, topic, partition_key, event_type, payload)
                VALUES (?, ?, ?, ?, ?, ?)
                """, id, event.aggregateId(), topic, partitionKey, event.eventType(), serialized);
    }
}
