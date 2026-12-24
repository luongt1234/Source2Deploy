package com.source2deploy.deployservice.rollout;

import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent.Condition;
import com.source2deploy.event.manifest.GroupInfrastructureResultEvent;
import com.source2deploy.event.manifest.GroupInfrastructureResultEvent.Target;
import com.source2deploy.event.manifest.GroupRolloutEvent;
import com.source2deploy.event.manifest.GroupRolloutEvent.*;
import com.source2deploy.event.manifest.GroupRuntimeResult;
import com.source2deploy.event.manifest.GroupRuntimeResult.State;

import java.time.Instant;
import java.util.*;

import static com.source2deploy.event.manifest.GroupRolloutEvent.Phase.*;
import static com.source2deploy.event.manifest.GroupRuntimeResult.Outcome.*;

/** One durable decision per engine observation. No Docker access or side effects. */
final class Rollout {
    private final GroupInfrastructureResultEvent plan;
    private final Set<String> jobs = new HashSet<>();
    private final Map<String, Service> services = new TreeMap<>();
    private final List<String> order = new ArrayList<>();
    private final long revision;

    Rollout(GroupInfrastructureResultEvent plan, GroupRolloutEvent previous) {
        this.plan = plan;
        plan.targets().values().forEach(t -> t.requires().forEach((key, condition) -> {
            if (condition == Condition.COMPLETED) jobs.add(key);
        }));
        if (previous == null) {
            revision = 1;
            plan.targets().forEach((key,t) -> services.put(key,
                    new Service(t.image(), Status.WAITING, Health.UNKNOWN, null)));
        } else {
            revision = previous.revision() + 1;
            order.addAll(previous.startOrder());
            services.putAll(previous.services());
        }
    }

    GroupRolloutEvent begin(Instant now) {
        var unresolved = new HashSet<>(services.keySet());
        for (var target : plan.targets().values()) {
            for (var edge : target.requires().entrySet()) {
                var required = plan.targets().get(edge.getKey());
                if (required == null || (edge.getValue() == Condition.READY && required.readinessSeconds() == null)
                        || jobs.contains(edge.getKey()) && edge.getValue() != Condition.COMPLETED)
                    return rollback(Failure.INVALID_REQUIREMENTS);
            }
        }
        while (!unresolved.isEmpty()) {
            if (!unresolved.removeIf(key -> Collections.disjoint(plan.targets().get(key).requires().keySet(), unresolved)))
                return rollback(Failure.INVALID_REQUIREMENTS);
        }
        return schedule(now);
    }

    GroupRolloutEvent observe(GroupRolloutEvent prior, GroupRuntimeResult result, Instant now) {
        if (prior.phase() == SWITCHING) {
            return result.outcome() == SWITCHED ? decision(HEALTHY,null,null) : rollback(Failure.INGRESS_ERROR);
        }
        if (prior.phase() == ROLLING_BACK) {
            var expected = plan.previous() == null ? REMOVED : RESTORED;
            if (result.outcome() != expected) return decision(ROLLBACK_FAILED, null, prior.errorCode());
            services.replaceAll((key,s) -> new Service(s.image(), Status.REMOVED, Health.UNKNOWN, null));
            return decision(ROLLED_BACK, null, prior.errorCode());
        }
        if (result.outcome() != OBSERVED || !result.states().keySet().equals(services.keySet()))
            return rollback(Failure.RUNTIME_ERROR);
        for (var entry : result.states().entrySet()) {
            var key = entry.getKey();
            var state = entry.getValue();
            var priorService = services.get(key);
            if (priorService.status() == Status.WAITING) {
                if (state != State.CREATED) return rollback(Failure.RUNTIME_ERROR);
                continue;
            }
            var health = switch (state) {
                case CHECKING -> Health.CHECKING;
                case HEALTHY -> Health.HEALTHY;
                case UNHEALTHY -> Health.UNHEALTHY;
                case RUNNING -> Health.NO_PROBE;
                default -> Health.UNKNOWN;
            };
            var deadline = priorService.deadline();
            Failure error = null;
            Status status = Status.STARTING;
            if (deadline != null && !now.isBefore(deadline)) error = Failure.TIMEOUT;
            else if (state == State.FAILED || state == State.CREATED) error = Failure.EXITED;
            else if (state == State.UNHEALTHY) error = Failure.UNHEALTHY;
            else if (state == State.EXITED_ZERO) {
                if (jobs.contains(key)) status = Status.COMPLETED;
                else error = Failure.EXITED;
            } else if (!jobs.contains(key)) {
                if (state == State.HEALTHY) status = Status.READY;
                else if (state == State.RUNNING && plan.targets().get(key).readinessSeconds() == null)
                    status = Status.RUNNING;
                else if (deadline == null) error = Failure.UNHEALTHY;
            }
            services.put(key, new Service(priorService.image(), error == null ? status : Status.FAILED,
                    health, status == Status.STARTING ? deadline : null));
            if (error != null) return rollback(error);
        }
        return schedule(now);
    }

    private boolean satisfied(String key, Condition condition) {
        var s = services.get(key);
        return switch (condition) {
            case COMPLETED -> s.status() == Status.COMPLETED;
            case READY -> s.status() == Status.READY;
            case STARTED -> s.status() == Status.RUNNING || s.status() == Status.READY || s.health() == Health.CHECKING;
        };
    }

    private GroupRolloutEvent schedule(Instant now) {
        for (var key : services.keySet()) {
            if (services.get(key).status() != Status.WAITING) continue;
            Target target = plan.targets().get(key);
            if (target.requires().entrySet().stream().allMatch(e -> satisfied(e.getKey(), e.getValue()))) {
                order.add(key);
                services.put(key, new Service(target.image(), Status.STARTING, Health.UNKNOWN,
                        now.plusSeconds(Objects.requireNonNullElse(target.readinessSeconds(), 60))));
                return decision(STARTING, key, null);
            }
        }
        boolean pending = services.values().stream().anyMatch(s ->
                s.status() == Status.STARTING || s.status() == Status.WAITING);
        if (pending) return decision(STARTING,null,null);
        return decision(plan.previous() == null ? HEALTHY : SWITCHING,null,null);
    }

    GroupRolloutEvent rollback(Failure error) {
        services.replaceAll((key,s) -> s.status() == Status.WAITING
                ? new Service(s.image(), Status.SKIPPED, s.health(), null) : s);
        return decision(ROLLING_BACK, null, error);
    }

    private GroupRolloutEvent decision(Phase phase, String key, Failure error) {
        return new GroupRolloutEvent(plan.commandId(), plan.releaseGroupId(), plan.projectId(), plan.environment(),
                plan.manifestVersion(), revision, phase, order, key, services, error, plan.previous());
    }
}
