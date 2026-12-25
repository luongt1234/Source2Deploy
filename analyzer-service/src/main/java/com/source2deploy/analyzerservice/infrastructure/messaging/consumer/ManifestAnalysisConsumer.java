package com.source2deploy.analyzerservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.analyzerservice.application.port.output.SourceArtifactReaderPort;
import com.source2deploy.analyzerservice.application.service.ManifestPlanner;
import com.source2deploy.analyzerservice.domain.detector.ProjectAnalysisEngine;
import com.source2deploy.analyzerservice.domain.exception.ArtifactReadException;
import com.source2deploy.analyzerservice.domain.model.PlanningException;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.manifest.ManifestAnalysisFailedEvent;
import com.source2deploy.event.manifest.ManifestAnalysisRequestedEvent;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.concurrent.TimeUnit;

@Component
public class ManifestAnalysisConsumer {
    private final SourceArtifactReaderPort reader;
    private final ProjectAnalysisEngine engine;
    private final ObjectMapper mapper;
    private final KafkaTemplate<String, Object> kafka;
    private final ManifestPlanner planner = new ManifestPlanner();

    public ManifestAnalysisConsumer(SourceArtifactReaderPort reader, ProjectAnalysisEngine engine,
                                    ObjectMapper mapper, KafkaTemplate<String, Object> kafka) {
        this.reader = reader;
        this.engine = engine;
        this.mapper = mapper;
        this.kafka = kafka;
    }

    @KafkaListener(topics = KafkaTopics.MANIFEST_ANALYSIS_EVENTS, groupId = "analyzer-manifest",
            containerFactory = "analysisKafkaListenerContainerFactory")
    public void receive(DomainEvent<?> event, Acknowledgment ack) throws Exception {
        if ("ManifestAnalysisRequestedEvent".equals(event.eventType())) {
            var request = mapper.convertValue(event.payload(), ManifestAnalysisRequestedEvent.class);
            var ref = request.analysis();
            if (!ref.commandId().equals(event.eventId()) || !ref.releaseGroupId().equals(event.correlationId())
                    || !ref.deploymentId().equals(event.aggregateId()))
                throw new IllegalArgumentException("Inconsistent manifest request");
            var result = analyze(request);
            var reply = DomainEvent.of(result.getClass().getSimpleName(), ref.deploymentId(), ref.releaseGroupId(), result);
            kafka.send(KafkaTopics.MANIFEST_ANALYSIS_EVENTS, ref.releaseGroupId().toString(), reply)
                    .get(30, TimeUnit.SECONDS);
        }
        ack.acknowledge();
    }

    private Object analyze(ManifestAnalysisRequestedEvent request) {
        var source = request.source();
        var snapshot = new SourceArtifactReaderPort.SnapshotRef(source.projectId(), source.sourceSnapshotId(),
                source.commitHash(), request.storagePath(), source.archiveChecksum(), source.sizeBytes());
        try (var workspace = reader.open(snapshot)) {
            return planner.propose(request, 1L, engine.discover(workspace.root()), workspace);
        } catch (ArtifactReadException ex) {
            if (ex.isRetryable()) throw ex;
            return new ManifestAnalysisFailedEvent(request.analysis(), source, ex.getErrorCode(), Instant.now());
        } catch (IllegalArgumentException ex) {
            String code = ex instanceof PlanningException problem ? problem.code() : "INVALID_MANIFEST";
            return new ManifestAnalysisFailedEvent(request.analysis(), source, code, Instant.now());
        }
    }
}
