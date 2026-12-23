package com.source2deploy.deploymentservice;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.deploymentservice.application.port.input.DeploymentWorkflowUseCase;
import com.source2deploy.deploymentservice.infrastructure.messaging.consumer.DeploymentChoreographyConsumer;
import com.source2deploy.deploymentservice.infrastructure.messaging.producer.JpaDeploymentOutboxAdapter;
import com.source2deploy.deploymentservice.infrastructure.persistence.entity.DeploymentOutboxEventJpaEntity;
import com.source2deploy.deploymentservice.infrastructure.persistence.repository.SpringDataDeploymentOutboxRepository;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.manifest.ManifestAnalysisRef;
import com.source2deploy.event.manifest.ManifestAnalysisRequestedEvent;
import com.source2deploy.event.manifest.ManifestSource;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LegacyWorkflowRoutingTest {
    @Test
    void manifestAnalysisUsesItsOwnTopicAndReleaseCorrelation() throws Exception {
        var repo = mock(SpringDataDeploymentOutboxRepository.class);
        var mapper = new ObjectMapper().findAndRegisterModules()
                // readTree would otherwise round fractional epoch seconds to a double.
                .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
        var outbox = new JpaDeploymentOutboxAdapter(repo, mapper);
        var ref = new ManifestAnalysisRef(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        var source = new ManifestSource(UUID.randomUUID(), UUID.randomUUID(), "a".repeat(40), "b".repeat(64), 10);
        var request = new ManifestAnalysisRequestedEvent(ref, source, "s3://bucket/key",
                Instant.parse("2026-12-23T07:34:48.912579700Z"));
        assertThrows(IllegalArgumentException.class, () -> outbox.enqueue(
                ref.commandId(), ref.deploymentId(), ref.stageExecutionId(), KafkaTopics.ANALYSIS_EVENTS,
                null, "AnalysisRequestedEvent", request));
        verifyNoInteractions(repo);
        outbox.enqueueManifestAnalysis(request);
        var saved = ArgumentCaptor.forClass(DeploymentOutboxEventJpaEntity.class);
        verify(repo).save(saved.capture());
        assertEquals(KafkaTopics.MANIFEST_ANALYSIS_EVENTS, saved.getValue().getTopic());
        assertNotEquals(KafkaTopics.ANALYSIS_EVENTS, saved.getValue().getTopic());
        var envelope = mapper.readTree(saved.getValue().getPayload());
        assertEquals("ManifestAnalysisRequestedEvent", envelope.path("eventType").asText());
        assertEquals(ref.commandId().toString(), envelope.path("eventId").asText());
        assertEquals(ref.releaseGroupId().toString(), envelope.path("correlationId").asText());
        assertEquals(request, mapper.treeToValue(envelope.path("payload"), ManifestAnalysisRequestedEvent.class));
    }

    @Test
    void misroutedGroupResultsNeverAdvanceSingleDeployment() {
        var workflow = mock(DeploymentWorkflowUseCase.class);
        var mapper = new ObjectMapper().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        var consumer = new DeploymentChoreographyConsumer(workflow, mapper);
        UUID id = UUID.randomUUID();
        var group = Map.of("releaseGroupId", UUID.randomUUID(), "serviceKey", "api",
                "manifestVersion", 2L, "sourceSnapshotId", UUID.randomUUID());
        var payload = Map.of("group", group, "deploymentId", id, "projectId", UUID.randomUUID(),
                "buildJobId", UUID.randomUUID(), "stageExecutionId", UUID.randomUUID());
        consumer.handleAnalysisEvents(DomainEvent.of("ManifestProposedEvent", id, id, payload));
        consumer.handleAnalysisEvents(DomainEvent.of("ManifestAnalysisFailedEvent", id, id, payload));
        consumer.handleBuildEvents(DomainEvent.of("BuildCompletedEvent", id, id, payload));
        consumer.handleBuildEvents(DomainEvent.of("BuildFailedEvent", id, id, payload));
        consumer.handleRegistryEvents(DomainEvent.of("ImagePushedEvent", id, id, payload));
        verifyNoInteractions(workflow);
    }
}
