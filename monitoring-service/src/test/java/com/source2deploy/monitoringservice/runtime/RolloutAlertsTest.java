package com.source2deploy.monitoringservice.runtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.manifest.GroupRolloutEvent;
import com.source2deploy.event.manifest.GroupRolloutEvent.Phase;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Testcontainers(disabledWithoutDocker = true)
class RolloutAlertsTest {
    @Container static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");
    final UUID command = UUID.randomUUID(), group = UUID.randomUUID(), project = UUID.randomUUID();

    private DomainEvent<?> decision(long revision, Phase phase) {
        var decision = new GroupRolloutEvent(command,group,project,"dev",1,revision,phase,List.of(),null,
                Map.of(),GroupRolloutEvent.Failure.TIMEOUT);
        return DomainEvent.of("GroupRolloutEvent",group,group,decision);
    }

    @Test void handlesReorderedEventsAndRetriesSameEnvelopeAcrossRestart() throws Exception {
        var source = new DriverManagerDataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword());
        Flyway.configure().dataSource(source).load().migrate();
        var db = new JdbcTemplate(source);
        var json = new ObjectMapper().findAndRegisterModules();
        KafkaTemplate<String,Object> kafka = mock(KafkaTemplate.class);
        var alerts = new RolloutAlerts(db,json,kafka);
        alerts.capture(decision(1,Phase.HEALTHY));
        alerts.capture(DomainEvent.of("GroupRolloutEvent",group,UUID.randomUUID(),
                decision(2,Phase.ROLLING_BACK).payload()));
        alerts.capture(DomainEvent.of("GroupRolloutEvent",group,group,Map.of("phase","invalid")));
        assertEquals(0,db.queryForObject("select count(*) from rollout_alerts",Integer.class));
        alerts.capture(decision(3,Phase.ROLLBACK_FAILED));
        alerts.capture(decision(2,Phase.ROLLING_BACK));
        alerts.capture(decision(3,Phase.ROLLBACK_FAILED));
        assertEquals(List.of("ROLLBACK_FAILED","ROLLOUT_TIMEOUT"),
                db.queryForList("select reason from rollout_alerts order by reason",String.class));
        when(kafka.send(anyString(),anyString(),any())).thenReturn(
                CompletableFuture.failedFuture(new IllegalStateException()),CompletableFuture.completedFuture(null));
        assertThrows(java.util.concurrent.ExecutionException.class,alerts::publish);
        var restarted = new RolloutAlerts(db,json,kafka);
        restarted.publish();
        restarted.publish();
        restarted.publish();
        var sent = org.mockito.ArgumentCaptor.forClass(DomainEvent.class);
        verify(kafka,times(3)).send(eq(KafkaTopics.GROUP_RUNTIME_ALERTS),eq(group.toString()),sent.capture());
        assertEquals(sent.getAllValues().get(0),sent.getAllValues().get(1));
        assertNotEquals(sent.getAllValues().get(1).eventId(),sent.getAllValues().get(2).eventId());
    }
}
