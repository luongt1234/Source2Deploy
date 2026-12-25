package com.source2deploy.analyzerservice;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.analyzerservice.application.port.output.SourceArtifactReaderPort;
import com.source2deploy.analyzerservice.domain.detector.ProjectAnalysisEngine;
import com.source2deploy.analyzerservice.domain.exception.ArtifactReadException;
import com.source2deploy.analyzerservice.infrastructure.messaging.consumer.ManifestAnalysisConsumer;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.manifest.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.Acknowledgment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ManifestAnalysisConsumerTest {
    final SourceArtifactReaderPort reader = mock(SourceArtifactReaderPort.class);
    final KafkaTemplate<String, Object> kafka = mock(KafkaTemplate.class);
    final Acknowledgment ack = mock(Acknowledgment.class);
    final ManifestAnalysisConsumer consumer = new ManifestAnalysisConsumer(reader, new ProjectAnalysisEngine(),
            new ObjectMapper().findAndRegisterModules(), kafka);
    final ManifestAnalysisRef ref = new ManifestAnalysisRef(UUID.randomUUID(), UUID.randomUUID(),
            UUID.randomUUID(), UUID.randomUUID());
    final ManifestSource source = new ManifestSource(UUID.randomUUID(), UUID.randomUUID(), "a".repeat(40), "b".repeat(64), 10);
    final DomainEvent<?> command = new DomainEvent<>(ref.commandId(), "ManifestAnalysisRequestedEvent",
            ref.deploymentId(), ref.releaseGroupId(), Instant.now(), 1,
            new ManifestAnalysisRequestedEvent(ref, source, "s3://bucket/source", Instant.now()));

    @Test
    void opensVerifiedSnapshotOnceAndAcknowledgesOnlyAfterPublish(@TempDir Path root) throws Exception {
        Files.writeString(root.resolve("Dockerfile"), "FROM alpine\nEXPOSE 8080");
        var workspace = mock(SourceArtifactReaderPort.ArtifactWorkspace.class);
        when(workspace.root()).thenReturn(root);
        when(reader.open(any())).thenReturn(workspace);
        when(kafka.send(anyString(), anyString(), any())).thenReturn(CompletableFuture.completedFuture(null));
        consumer.receive(command, ack);
        verify(reader).open(new SourceArtifactReaderPort.SnapshotRef(source.projectId(), source.sourceSnapshotId(),
                source.commitHash(), "s3://bucket/source", source.archiveChecksum(), source.sizeBytes()));
        var payload = ArgumentCaptor.forClass(DomainEvent.class);
        var order = inOrder(workspace, kafka, ack);
        order.verify(workspace).close();
        order.verify(kafka).send(eq(KafkaTopics.MANIFEST_ANALYSIS_EVENTS), eq(ref.releaseGroupId().toString()), payload.capture());
        order.verify(ack).acknowledge();
        var result = assertInstanceOf(ManifestProposedEvent.class, payload.getValue().payload());
        assertEquals(source, result.draft().source());
        assertEquals(ref, result.analysis());
        assertEquals(1, result.draft().services().size());
    }

    @Test
    void terminalErrorsAreRedactedAndBrokerFailureIsNotAcknowledged() throws Exception {
        when(reader.open(any())).thenThrow(new ArtifactReadException("CHECKSUM_MISMATCH", "secret", false));
        when(kafka.send(anyString(), anyString(), any())).thenReturn(CompletableFuture.failedFuture(new RuntimeException()));
        assertThrows(Exception.class, () -> consumer.receive(command, ack));
        verifyNoInteractions(ack);
        verify(kafka).send(anyString(), anyString(), argThat(value -> value instanceof DomainEvent<?> e
                && e.payload() instanceof ManifestAnalysisFailedEvent failed
                && failed.errorCode().equals("CHECKSUM_MISMATCH") && !e.toString().contains("secret")));
    }

    @Test
    void ignoresResponsesOnSharedTopic() throws Exception {
        consumer.receive(DomainEvent.of("ManifestProposedEvent", UUID.randomUUID(), UUID.randomUUID(), "ignored"), ack);
        verify(ack).acknowledge();
        verifyNoInteractions(reader, kafka);
    }
}
