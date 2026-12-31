package com.source2deploy.event.project;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ProjectGrantChangedEventTest {
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();

    @Test
    void roundTripsGrantedAndRevokedEvents() throws Exception {
        assertEquals("project.events", KafkaTopics.PROJECT_EVENTS);
        assertEquals("project.events.DLT", KafkaTopics.PROJECT_EVENTS_DLT);

        UUID projectId = UUID.randomUUID();
        Instant now = Instant.parse("2026-12-30T03:00:00Z");

        var granted = new ProjectGrantChangedEvent(
                projectId, "primary", "https://github.com/example/app.git",
                "dev", "alice", ProjectGrantChangedEvent.Action.GRANTED, 1L, now);
        var envelope = DomainEvent.of("ProjectGrantChangedEvent", projectId, projectId, granted);

        String json = mapper.writeValueAsString(envelope);
        var decodedEnvelope = mapper.readValue(json, DomainEvent.class);
        var decoded = mapper.convertValue(decodedEnvelope.payload(), ProjectGrantChangedEvent.class);

        assertEquals(granted, decoded);
        assertEquals("ProjectGrantChangedEvent", decodedEnvelope.eventType());

        var revoked = new ProjectGrantChangedEvent(
                projectId, "primary", "https://github.com/example/app.git",
                "dev", "alice", ProjectGrantChangedEvent.Action.REVOKED, 2L, now.plusSeconds(10));
        var decodedRevoked = mapper.readValue(mapper.writeValueAsString(revoked), ProjectGrantChangedEvent.class);
        assertEquals(revoked, decodedRevoked);
    }

    @Test
    void rejectsInvalidFieldsAndNonPositiveRevision() {
        UUID projectId = UUID.randomUUID();
        Instant now = Instant.now();

        assertThrows(NullPointerException.class, () -> new ProjectGrantChangedEvent(
                null, "primary", "https://github.com/example/app.git", "dev", "alice",
                ProjectGrantChangedEvent.Action.GRANTED, 1L, now));
        assertThrows(IllegalArgumentException.class, () -> new ProjectGrantChangedEvent(
                projectId, " ", "https://github.com/example/app.git", "dev", "alice",
                ProjectGrantChangedEvent.Action.GRANTED, 1L, now));
        assertThrows(IllegalArgumentException.class, () -> new ProjectGrantChangedEvent(
                projectId, "primary", "", "dev", "alice",
                ProjectGrantChangedEvent.Action.GRANTED, 1L, now));
        assertThrows(IllegalArgumentException.class, () -> new ProjectGrantChangedEvent(
                projectId, "primary", "https://github.com/example/app.git", "dev", "alice",
                ProjectGrantChangedEvent.Action.GRANTED, 0L, now));
        assertThrows(IllegalArgumentException.class, () -> new ProjectGrantChangedEvent(
                projectId, "primary", "https://github.com/example/app.git", "dev", "alice",
                ProjectGrantChangedEvent.Action.REVOKED, -5L, now));
    }
}
