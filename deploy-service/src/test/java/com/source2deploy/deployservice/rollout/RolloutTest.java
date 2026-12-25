package com.source2deploy.deployservice.rollout;

import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent.Condition;
import com.source2deploy.event.manifest.GroupInfrastructureResultEvent;
import com.source2deploy.event.manifest.GroupInfrastructureResultEvent.Target;
import com.source2deploy.event.manifest.GroupRolloutEvent;
import com.source2deploy.event.manifest.GroupRolloutEvent.*;
import com.source2deploy.event.manifest.GroupRuntimeResult;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.*;

import static com.source2deploy.event.manifest.GroupRuntimeResult.Outcome.*;
import static com.source2deploy.event.manifest.GroupRuntimeResult.State.*;
import static org.junit.jupiter.api.Assertions.*;

class RolloutTest {
    static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");
    static final String IMAGE = "test.local/worker@sha256:" + "a".repeat(64);

    static GroupInfrastructureResultEvent plan(Condition condition, Integer timeout) {
        return new GroupInfrastructureResultEvent(UUID.randomUUID(), UUID.randomUUID(), 1, UUID.randomUUID(),
                "dev", "network", 1234, Map.of("api","api","worker","worker"), null,
                Map.of("api",new Target(IMAGE,null,Map.of("worker",condition)),
                        "worker",new Target(IMAGE,timeout,Map.of())));
    }

    GroupInfrastructureResultEvent plan = plan(Condition.READY,10);
    GroupRolloutEvent begin() { return new Rollout(plan,null).begin(NOW); }

    GroupRolloutEvent next(GroupRolloutEvent prior, GroupRuntimeResult.State worker,
                           GroupRuntimeResult.State api, long time) {
        return new Rollout(plan,prior).observe(prior,new GroupRuntimeResult(plan.commandId(),plan.releaseGroupId(),
                prior.revision(), OBSERVED,Map.of("worker",worker,"api",api)), NOW.plusSeconds(time));
    }

    @Test void holdsUntilReadyAndKeepsCheckingExistingWorkloads() {
        var first = begin();
        assertEquals("worker", first.startKey());
        var waiting = next(first,CHECKING,CREATED,1);
        assertNull(waiting.startKey());
        assertEquals(Status.WAITING,waiting.services().get("api").status());
        var open = next(waiting,HEALTHY,CREATED,4);
        assertEquals(List.of("worker","api"),open.startOrder());
        var complete = next(open,HEALTHY,RUNNING,11);
        assertEquals(Phase.HEALTHY,complete.phase());
        assertEquals(Health.NO_PROBE,complete.services().get("api").health());
        assertEquals(Failure.UNHEALTHY,next(open,UNHEALTHY,RUNNING,5).errorCode());
    }

    @Test void failureRequiresAcknowledgedRemoval() {
        var failed = next(begin(),UNHEALTHY,CREATED,5);
        assertEquals(Phase.ROLLING_BACK,failed.phase());
        assertEquals(Status.SKIPPED,failed.services().get("api").status());
        for (var outcome : List.of(REMOVED, ERROR)) {
            var end = new Rollout(plan,failed).observe(failed,new GroupRuntimeResult(plan.commandId(),
                    plan.releaseGroupId(),failed.revision(),outcome,Map.of()),NOW);
            assertEquals(outcome == REMOVED ? Phase.ROLLED_BACK : Phase.ROLLBACK_FAILED,end.phase());
            assertEquals(Failure.UNHEALTHY,end.errorCode());
        }
    }

    @Test void originalDeadlineSurvivesRestartAndLateHealthyReport() {
        var pending = next(begin(),CHECKING,CREATED,8);
        assertEquals(Failure.TIMEOUT,next(pending,HEALTHY,CREATED,10).errorCode());
        assertEquals(Failure.TIMEOUT,next(pending,RUNNING,CREATED,11).errorCode());
        assertEquals(Failure.EXITED,next(begin(),EXITED_ZERO,CREATED,1).errorCode());
        assertEquals(Failure.RUNTIME_ERROR,next(begin(),CHECKING,RUNNING,1).errorCode());
    }

    @Test void distinguishesStartedReadyAndOneShot() {
        plan = plan(Condition.STARTED,10);
        assertEquals("api",next(begin(),CHECKING,CREATED,1).startKey());
        plan = plan(Condition.READY,null);
        assertEquals(Failure.INVALID_REQUIREMENTS,begin().errorCode());
        plan = plan(Condition.COMPLETED,null);
        var pending = next(begin(),RUNNING,CREATED,1);
        assertNull(pending.startKey());
        assertEquals(Failure.EXITED,next(pending,FAILED,CREATED,2).errorCode());
        var open = next(pending,EXITED_ZERO,CREATED,2);
        assertEquals("api",open.startKey());
        assertEquals(Phase.HEALTHY,next(open,EXITED_ZERO,RUNNING,3).phase());
    }
}
