package com.source2deploy.deployservice.rollout;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent.Condition;
import com.source2deploy.event.manifest.GroupInfrastructureResultEvent;
import com.source2deploy.event.manifest.GroupRolloutEvent;
import com.source2deploy.event.manifest.GroupRuntimeResult;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.source2deploy.event.manifest.GroupRuntimeResult.State.*;

@Testcontainers(disabledWithoutDocker = true)
class RolloutWorkerTest {
    @Container static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");
    final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    final KafkaTemplate<String,Object> kafka = mock(KafkaTemplate.class);
    final GroupInfrastructureResultEvent plan = RolloutTest.plan(Condition.READY,30);
    final UUID group = plan.releaseGroupId();
    final DomainEvent<?> prepared = DomainEvent.of("GroupInfrastructureResultEvent",group,group,plan);
    JdbcTemplate db;
    RolloutWorker worker;

    @BeforeEach void database() {
        var source = new DriverManagerDataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword());
        Flyway.configure().dataSource(source).load().migrate();
        db = new JdbcTemplate(source);
        db.execute("truncate rollout_groups,rollout_projects");
        worker = new RolloutWorker(db,json,kafka);
    }

    GroupRolloutEvent last() throws Exception {
        var decision = db.queryForObject("select decision from rollout_groups",String.class);
        return json.treeToValue(json.readTree(decision).required("payload"),GroupRolloutEvent.class);
    }

    DomainEvent<?> observation(long revision) {
        return DomainEvent.of("GroupRuntimeResult",group,group,new GroupRuntimeResult(plan.commandId(),group,
                revision,GroupRuntimeResult.Outcome.OBSERVED,Map.of("api",CREATED,"worker",CHECKING)));
    }

    @Test void gatesNewWorkAndKeepsActiveReleaseAcrossRestarts() throws Exception {
        worker.prepared(prepared);
        db.update("insert into rollout_projects values (?,'dev',true)",plan.projectId());
        worker.prepared(DomainEvent.of("GroupInfrastructureResultEvent",group,group,
                new GroupInfrastructureResultEvent(plan.commandId(),group,1,plan.projectId(),"dev","network",
                        1234,plan.containers(),null)));
        worker.prepared(DomainEvent.of("GroupInfrastructureResultEvent",group,UUID.randomUUID(),plan));
        assertEquals(0,db.queryForObject("select count(*) from rollout_groups",Integer.class));
        worker.prepared(prepared);
        worker.prepared(prepared);
        assertEquals(1,last().revision());
        db.update("update rollout_projects set enabled=false");
        var previous = last().services().get("worker").deadline();
        worker = new RolloutWorker(db,json,kafka);
        worker.observed(observation(5));
        worker.observed(observation(1));
        worker.observed(observation(1));
        assertEquals(2,last().revision());
        assertEquals(previous,last().services().get("worker").deadline());
        assertEquals(GroupRolloutEvent.Status.WAITING,last().services().get("api").status());
    }

    @Test void failedDeliveryRetriesSameEnvelopeAndMissingAcknowledgementFailsClosed() throws Exception {
        db.update("insert into rollout_projects values (?,'dev',true)",plan.projectId());
        worker.prepared(prepared);
        when(kafka.send(anyString(),anyString(),any())).thenReturn(CompletableFuture.failedFuture(
                new IllegalStateException()),CompletableFuture.completedFuture(null));
        assertThrows(Exception.class,worker::publish);
        worker = new RolloutWorker(db,json,kafka);
        worker.publish();
        worker.publish();
        var events = org.mockito.ArgumentCaptor.forClass(DomainEvent.class);
        verify(kafka,times(2)).send(anyString(),eq(group.toString()),events.capture());
        assertEquals(events.getAllValues().getFirst(),events.getAllValues().getLast());
        db.update("update rollout_groups set expires_at=now()");
        worker.expire();
        assertEquals(GroupRolloutEvent.Phase.ROLLING_BACK,last().phase());
        worker.observed(observation(1));
        assertEquals(2,last().revision());
        db.update("update rollout_groups set expires_at=now()");
        worker.expire();
        assertEquals(GroupRolloutEvent.Phase.ROLLBACK_FAILED,last().phase());
        assertEquals(GroupRolloutEvent.Failure.TIMEOUT,last().errorCode());
    }
}
