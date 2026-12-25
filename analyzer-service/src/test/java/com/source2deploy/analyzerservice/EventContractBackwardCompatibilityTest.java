package com.source2deploy.analyzerservice;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.source2deploy.analyzerservice.application.service.AnalysisApplicationService;
import com.source2deploy.analyzerservice.infrastructure.messaging.consumer.AnalysisRequestedConsumer;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.analysis.AnalysisCompletedEvent;
import com.source2deploy.event.analysis.BuildConfigurationDto;
import com.source2deploy.event.analysis.BuildPlanDto;
import com.source2deploy.event.analysis.BuildPlanMode;
import com.source2deploy.event.build.BuildRequestedEvent;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.Acknowledgment;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class EventContractBackwardCompatibilityTest {

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void legacyListenerAcknowledgesMisroutedManifestWithoutAnalyzing() {
        var service = mock(AnalysisApplicationService.class);
        var ack = mock(Acknowledgment.class);
        var listener = new AnalysisRequestedConsumer(service, mapper);
        listener.handleAnalysisRequested(DomainEvent.of("ManifestAnalysisRequestedEvent",
                UUID.randomUUID(), UUID.randomUUID(), Map.of()), ack);
        verifyNoInteractions(service);
        verify(ack).acknowledge();
    }

    @Test
    void shouldDeserializeLegacyAnalysisCompletedAndBuildRequestedWithoutBuildPlan() throws Exception {
        UUID jobId = UUID.randomUUID();
        UUID depId = UUID.randomUUID();
        UUID projId = UUID.randomUUID();

        String legacyAnalysisJson = """
                {
                  "analysisJobId": "%s",
                  "deploymentId": "%s",
                  "projectId": "%s",
                  "detectedLanguage": "Java",
                  "detectedFramework": "Spring Boot",
                  "runtimeVersion": "21",
                  "buildTool": "maven",
                  "port": 8080,
                  "dockerfilePath": "Dockerfile",
                  "analyzedAt": "2026-12-07T00:00:00Z"
                }
                """.formatted(jobId, depId, projId);

        AnalysisCompletedEvent parsedAnalysis = mapper.readValue(legacyAnalysisJson, AnalysisCompletedEvent.class);
        assertEquals(jobId, parsedAnalysis.analysisJobId());
        assertNull(parsedAnalysis.buildPlan());
        assertEquals("Dockerfile", parsedAnalysis.dockerfilePath());

        String legacyBuildJson = """
                {
                  "buildJobId": "%s",
                  "deploymentId": "%s",
                  "projectId": "%s",
                  "repositoryUrl": "https://github.com/org/repo",
                  "branch": "main",
                  "commitHash": "abc123",
                  "dockerfilePath": "Dockerfile",
                  "buildTool": "maven",
                  "requestedAt": "2026-12-07T00:00:00Z"
                }
                """.formatted(jobId, depId, projId);

        BuildRequestedEvent parsedBuild = mapper.readValue(legacyBuildJson, BuildRequestedEvent.class);
        assertEquals("Dockerfile", parsedBuild.dockerfilePath());
        assertNull(parsedBuild.buildPlan());
    }

    @Test
    void shouldRoundTripVersionedBuildPlanInAnalysisAndBuildEvents() throws Exception {
        UUID snapshotId = UUID.randomUUID();
        BuildPlanDto plan = BuildPlanDto.generatedConfig(
                snapshotId,
                "api",
                "api",
                new BuildConfigurationDto("eclipse-temurin:21-jre-alpine", "mvn package", "java -jar app.jar", 9090,
                        Map.of("JAVA_VERSION", "21")),
                9090
        );

        AnalysisCompletedEvent event = new AnalysisCompletedEvent(
                UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), snapshotId,
                "Java", "Spring Boot", "21", "maven", 9090, null, plan, Instant.now());

        String json = mapper.writeValueAsString(event);
        AnalysisCompletedEvent restored = mapper.readValue(json, AnalysisCompletedEvent.class);

        assertNotNull(restored.buildPlan());
        assertEquals(BuildPlanMode.GENERATED_CONFIG, restored.buildPlan().mode());
        assertEquals("api", restored.buildPlan().appRoot());
        assertEquals(9090, restored.buildPlan().targetPort());
        assertNull(restored.dockerfilePath());
    }
}
