package com.source2deploy.monitoringservice;

import com.source2deploy.monitoringservice.domain.model.DeploymentLog;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.build.ReleaseBuildProgressEvent;
import com.source2deploy.monitoringservice.domain.repository.DeploymentLogRepository;
import com.source2deploy.monitoringservice.application.service.MonitoringApplicationService;
import com.source2deploy.monitoringservice.infrastructure.messaging.consumer.ReleaseMonitoringConsumer;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.Mockito.*;

import static org.junit.jupiter.api.Assertions.*;

class MonitoringTest {

    @Test
    void shouldCreateDeploymentLog() {
        UUID deploymentId = UUID.randomUUID();
        DeploymentLog log = DeploymentLog.create(deploymentId, "BuildService", "INFO", "Docker build initiated");

        assertNotNull(log.getId());
        assertEquals(deploymentId, log.getDeploymentId());
        assertEquals("BuildService", log.getSourceService());
        assertEquals("INFO", log.getLogLevel());
        assertEquals("Docker build initiated", log.getMessage());
    }
    @Test
    void progressUsesStableIdAndNeverCopiesWorkerOutput() {
        var repo = mock(DeploymentLogRepository.class);
        var mapper = new ObjectMapper().disable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        var consumer = new ReleaseMonitoringConsumer(new MonitoringApplicationService(repo), mapper);
        UUID group = UUID.randomUUID();
        UUID child = UUID.randomUUID();
        var progress = new ReleaseBuildProgressEvent(group, child, "api", UUID.randomUUID(), 2,
                "FAILED", "BUILD_FAILED", Map.of("FAILED", 1L), List.of("api"));
        var body = mapper.valueToTree(progress).deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) body).put("reason", "TOKEN=private");
        var event = DomainEvent.of("ReleaseBuildProgressEvent", child, group, body);
        consumer.capture(event);
        consumer.capture(event);
        consumer.capture(DomainEvent.of("ReleaseBuildProgressEvent", UUID.randomUUID(), group, body));
        ((com.fasterxml.jackson.databind.node.ObjectNode) body).put("serviceKey", "api\nTOKEN=private");
        consumer.capture(event);
        var logs = ArgumentCaptor.forClass(DeploymentLog.class);
        verify(repo, times(2)).save(logs.capture());
        for (var log : logs.getAllValues()) {
            assertEquals(event.eventId(), log.getId());
            assertTrue(log.getMessage().contains("group=" + group + " service=api attempt=2"));
            assertFalse(log.getMessage().contains("private"));
        }
    }
}
