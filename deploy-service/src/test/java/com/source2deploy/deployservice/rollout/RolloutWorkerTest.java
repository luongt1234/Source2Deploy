package com.source2deploy.deployservice.rollout;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent.Condition;
import com.source2deploy.event.manifest.GroupInfrastructureResultEvent;
import com.source2deploy.event.manifest.GroupRolloutEvent;
import com.source2deploy.event.manifest.GroupRolloutControl;
import com.source2deploy.event.manifest.GroupRolloutControl.Operation;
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
        db.execute("truncate rollout_controls,rollout_groups,rollout_projects");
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

    private void report(GroupInfrastructureResultEvent release, long revision, GroupRuntimeResult.Outcome outcome) {
        var id = release.releaseGroupId();
        var states = Map.of("worker",HEALTHY,"api",revision==1 ? CREATED : RUNNING);
        worker.observed(DomainEvent.of("GroupRuntimeResult",id,id,
                new GroupRuntimeResult(release.commandId(),id,revision,outcome,states)));
    }

    private GroupInfrastructureResultEvent upgrade(GroupInfrastructureResultEvent old) {
        var updated = new GroupInfrastructureResultEvent(UUID.randomUUID(),UUID.randomUUID(),1,plan.projectId(),
                "dev","alternate",1234,plan.containers(),null,plan.targets(),
                new GroupInfrastructureResultEvent.Stable(old.commandId(),old.releaseGroupId(),
                        Map.of("worker",RolloutTest.IMAGE,"api",RolloutTest.IMAGE)));
        var id = updated.releaseGroupId();
        worker.prepared(DomainEvent.of("GroupInfrastructureResultEvent",id,id,updated));
        return updated;
    }

    private UUID stable() {
        return db.queryForObject("select command_id from rollout_groups where stable",UUID.class);
    }

    private String phase(GroupInfrastructureResultEvent release) {
        return db.queryForObject("select phase from rollout_groups where command_id=?",String.class,release.commandId());
    }

    @Test void requiresVerifiedSwitchOrRestoreAndRejectsStalePredecessor() {
        var observed = GroupRuntimeResult.Outcome.OBSERVED;
        db.update("insert into rollout_projects values (?,'dev',true)",plan.projectId());
        worker.prepared(prepared);
        report(plan,1,observed);
        report(plan,2,observed);
        assertEquals(plan.commandId(),stable());
        var failed = upgrade(plan);
        report(failed,1,observed);
        report(failed,2,observed);
        assertEquals("SWITCHING",phase(failed));
        assertEquals(plan.commandId(),stable());
        worker = new RolloutWorker(db,json,kafka);
        db.update("update rollout_groups set expires_at=now() where phase='SWITCHING'");
        report(failed,3,GroupRuntimeResult.Outcome.SWITCHED);
        assertEquals(plan.commandId(),stable());
        worker.expire();
        report(failed,3,GroupRuntimeResult.Outcome.SWITCHED);
        assertEquals("ROLLING_BACK",phase(failed));
        report(failed,4,GroupRuntimeResult.Outcome.RESTORED);
        assertEquals("ROLLED_BACK",phase(failed));
        assertEquals(plan.commandId(),stable());

        var next = upgrade(plan);
        report(next,1,observed);
        report(next,2,observed);
        report(next,3,GroupRuntimeResult.Outcome.SWITCHED);
        assertEquals(next.commandId(),stable());
        upgrade(plan);
        assertEquals(3,db.queryForObject("select count(*) from rollout_groups",Integer.class));

        var broken = upgrade(next);
        report(broken,1,GroupRuntimeResult.Outcome.ERROR);
        report(broken,2,GroupRuntimeResult.Outcome.REMOVED);
        assertEquals("ROLLBACK_FAILED",phase(broken));
        assertEquals(next.commandId(),stable());
        upgrade(next);
        assertEquals(4,db.queryForObject("select count(*) from rollout_groups",Integer.class));
    }

    private DomainEvent<?> control(GroupInfrastructureResultEvent plan, Operation op, long revision) {
        var request = new GroupRolloutControl(UUID.randomUUID(),plan.commandId(),plan.releaseGroupId(),
                plan.projectId(),plan.environment(),plan.manifestVersion(),op,revision);
        return new DomainEvent<>(request.requestId(),"GroupRolloutControl",plan.releaseGroupId(),
                plan.releaseGroupId(),RolloutTest.NOW,1,json.convertValue(request,Map.class));
    }

    private String outcome(DomainEvent<?> request) {
        return db.queryForObject("select response#>>'{payload,outcome}' from rollout_controls where request_id=?",
                String.class,request.eventId());
    }

    @Test void cancellationWinsOverLateObservationsAndRecoveryIsBoundToFailure() throws Exception {
        db.update("insert into rollout_projects values (?,'dev',true)",plan.projectId());
        worker.prepared(prepared);
        var cancel = control(plan,Operation.CANCEL,1);
        worker.observed(observation(1));
        db.update("update rollout_projects set enabled=false");
        worker.control(DomainEvent.of("GroupRolloutControl",group,group,cancel.payload()));
        assertEquals(2,last().revision());
        worker.control(cancel);
        worker = new RolloutWorker(db,json,kafka);
        worker.control(cancel);
        worker.observed(observation(2));
        assertEquals("APPLIED",outcome(cancel));
        assertEquals(3,last().revision());
        assertEquals(GroupRolloutEvent.Failure.CANCELLED,last().errorCode());
        assertEquals(GroupRolloutEvent.Status.SKIPPED,last().services().get("api").status());
        report(plan,3,GroupRuntimeResult.Outcome.ERROR);
        assertEquals("ROLLBACK_FAILED",phase(plan));
        var stale = control(plan,Operation.RETRY_ROLLBACK,3);
        worker.control(stale);
        assertEquals("STALE",outcome(stale));
        var repair = control(plan,Operation.RETRY_ROLLBACK,4);
        worker.control(repair);
        worker.control(repair);
        assertEquals(5,last().revision());
        assertEquals("ROLLING_BACK",phase(plan));
        report(plan,5,GroupRuntimeResult.Outcome.REMOVED);
        assertEquals("ROLLED_BACK",phase(plan));
        assertEquals(GroupRolloutEvent.Failure.CANCELLED,last().errorCode());
        assertEquals(3,db.queryForObject("select count(*) from rollout_controls",Integer.class));
        when(kafka.send(anyString(),anyString(),any())).thenReturn(
                CompletableFuture.failedFuture(new IllegalStateException()),CompletableFuture.completedFuture(null));
        assertThrows(java.util.concurrent.ExecutionException.class,worker::publishControl);
        worker.publishControl();
        var sent = org.mockito.ArgumentCaptor.forClass(DomainEvent.class);
        verify(kafka,times(2)).send(eq("group.rollout.control.results"),eq(group.toString()),sent.capture());
        assertEquals(sent.getAllValues().getFirst(),sent.getAllValues().getLast());
    }

    @Test void cancelSwitchRestoresExistingReleaseAndCannotUndoCommittedPromotion() {
        db.update("insert into rollout_projects values (?,'dev',true)",plan.projectId());
        worker.prepared(prepared);
        report(plan,1,GroupRuntimeResult.Outcome.OBSERVED);
        report(plan,2,GroupRuntimeResult.Outcome.OBSERVED);
        var late = control(plan,Operation.CANCEL,1);
        worker.control(late);
        assertEquals("TOO_LATE",outcome(late));
        db.update("update rollout_projects set enabled=false");
        upgrade(plan);
        assertEquals(1,db.queryForObject("select count(*) from rollout_groups",Integer.class));
        db.update("update rollout_projects set enabled=true");
        var next = upgrade(plan);
        report(next,1,GroupRuntimeResult.Outcome.OBSERVED);
        report(next,2,GroupRuntimeResult.Outcome.OBSERVED);
        assertEquals("SWITCHING",phase(next));
        db.update("update rollout_projects set enabled=false");
        worker.control(control(next,Operation.CANCEL,3));
        report(next,3,GroupRuntimeResult.Outcome.SWITCHED);
        assertEquals("ROLLING_BACK",phase(next));
        report(next,4,GroupRuntimeResult.Outcome.RESTORED);
        assertEquals("ROLLED_BACK",phase(next));
        assertEquals(plan.commandId(),stable());

        db.update("update rollout_projects set enabled=true");
        var successor = upgrade(plan);
        report(successor,1,GroupRuntimeResult.Outcome.OBSERVED);
        report(successor,2,GroupRuntimeResult.Outcome.OBSERVED);
        report(successor,3,GroupRuntimeResult.Outcome.SWITCHED);
        assertEquals(successor.commandId(),stable());
        assertEquals("HEALTHY",phase(plan));
        assertEquals("ROLLED_BACK",phase(next));
        assertEquals("HEALTHY",phase(successor));
    }
}
