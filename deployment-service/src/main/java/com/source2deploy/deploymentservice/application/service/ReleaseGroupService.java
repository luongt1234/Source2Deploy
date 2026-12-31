package com.source2deploy.deploymentservice.application.service;

import com.source2deploy.deploymentservice.application.port.output.DeploymentOutboxPort;
import com.source2deploy.deploymentservice.application.port.output.ProjectConcurrencyGuardPort;
import com.source2deploy.deploymentservice.domain.exception.ReleaseException;
import com.source2deploy.deploymentservice.domain.model.ReleaseGroup;
import com.source2deploy.deploymentservice.domain.model.ReleaseGroup.*;
import com.source2deploy.deploymentservice.domain.model.ReleasePolicy.Approve;
import com.source2deploy.deploymentservice.domain.model.ReleasePolicy.Create;
import com.source2deploy.deploymentservice.infrastructure.persistence.ReleaseStore;
import com.source2deploy.deploymentservice.infrastructure.persistence.ReleaseRuntimeStore;
import com.source2deploy.deploymentservice.domain.model.RuntimeReport;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.manifest.GroupRolloutControl;
import com.source2deploy.event.manifest.GroupRolloutEvent.Phase;
import com.source2deploy.event.build.BuildCancelRequestedEvent;
import com.source2deploy.event.build.BuildGroupRef;
import com.source2deploy.event.source.SourceFetchRequestedEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.source2deploy.deploymentservice.domain.exception.ReleaseException.Reason.*;
import static com.source2deploy.deploymentservice.domain.model.ReleaseGroup.Status.*;

@Service
@Transactional
public class ReleaseGroupService {
    private final ReleaseStore store;
    private final ReleaseRuntimeStore runtime;
    private final DeploymentOutboxPort outbox;
    private final ProjectConcurrencyGuardPort concurrencyGuard;
    private final Clock clock;
    private final Duration timeout;
    private final boolean rolloutEnabled;
    private final BuildReusePlanner reusePlanner;

    @org.springframework.beans.factory.annotation.Autowired
    public ReleaseGroupService(ReleaseStore store, ReleaseRuntimeStore runtime, DeploymentOutboxPort outbox,
                               ProjectConcurrencyGuardPort concurrencyGuard, Clock clock,
                               @Value("${deployment.timeout.stage-minutes:15}") long minutes,
                               @Value("${RELEASE_ROLLOUT_ENABLED:false}") boolean rolloutEnabled, BuildReusePlanner reusePlanner) {
        this.reusePlanner = reusePlanner;
        this.rolloutEnabled = rolloutEnabled;
        this.store = store;
        this.runtime = runtime;
        this.outbox = outbox;
        this.concurrencyGuard = concurrencyGuard;
        this.clock = clock;
        this.timeout = Duration.ofMinutes(minutes);
    }

    public ReleaseGroupService(ReleaseStore store, ReleaseRuntimeStore runtime, DeploymentOutboxPort outbox, Clock clock,
                               long minutes, boolean rolloutEnabled, BuildReusePlanner reusePlanner) {
        this(store, runtime, outbox, projectId -> java.util.Optional.empty(), clock, minutes, rolloutEnabled, reusePlanner);
    }

    public Receipt create(String subject, String key, Create input) {
        if (input.polyrepo()) {
            for (var src : input.sources()) {
                store.requireGrant(input.projectId(), input.environment(), subject, src.repositoryUrl());
            }
        } else {
            store.requireGrant(input.projectId(), input.environment(), subject, input.repositoryUrl());
        }
        return store.once(subject, key, List.of("create", input), () -> {
            if (concurrencyGuard.lockAndFindActiveRun(input.projectId()).isPresent()) {
                throw new ReleaseException(CONFLICT, "PROJECT_RUN_IN_PROGRESS");
            }
            UUID group = UUID.randomUUID();
            UUID coordinator = UUID.randomUUID();
            UUID stage = UUID.randomUUID();
            var now = clock.instant();
            if (input.polyrepo()) {
                var groupSources = store.createPolyrepo(group, coordinator, stage, subject, input, now.plus(timeout));
                for (var src : groupSources) {
                    var fetch = new SourceFetchRequestedEvent(src.fetchCommandId(), src.fetchDeploymentId(),
                            src.stageId(), input.projectId(), src.repositoryUrl(), src.branch(),
                            src.requestedCommitHash(), now);
                    outbox.enqueue(src.fetchCommandId(), src.fetchDeploymentId(), src.stageId(),
                            KafkaTopics.SOURCE_EVENTS, src.fetchDeploymentId().toString(),
                            "SourceFetchRequestedEvent", fetch);
                }
                return new Receipt(group, FETCHING_SOURCE, null);
            }
            UUID command = UUID.randomUUID();
            store.create(group, coordinator, stage, command, subject, input, now.plus(timeout));
            var fetch = new SourceFetchRequestedEvent(command, coordinator, stage, input.projectId(),
                    input.repositoryUrl(), input.branch(), input.commitHash(), now);
            outbox.enqueue(command, coordinator, stage, KafkaTopics.SOURCE_EVENTS, coordinator.toString(),
                    "SourceFetchRequestedEvent", fetch);
            return new Receipt(group, FETCHING_SOURCE, null);
        });
    }

    private ReleaseGroup authorized(UUID id, String subject, boolean lock) {
        var group = store.byId(id, lock);
        if (!group.owner().equals(subject)) throw new ReleaseException(FORBIDDEN, "RELEASE_FORBIDDEN");
        var polySources = store.sources(id);
        if (polySources.isEmpty()) {
            store.requireGrant(group.projectId(), group.environment(), subject, group.repositoryUrl());
        } else {
            for (var src : polySources) {
                store.requireGrant(group.projectId(), group.environment(), subject, src.repositoryUrl());
            }
        }
        return group;
    }

    public Details details(UUID id, String subject) {
        var g = authorized(id, subject, false);
        return new Details(id, g.projectId(), g.environment(), g.status(), g.errorCode(),
                g.snapshotExpiresAt(), store.proposal(g), store.approval(g), store.children(id), store.rollout(id), store.controls(id), store.reuse(id));
    }

    public RuntimeReport runtime(UUID id, String subject, String key, int limit) {
        var group = authorized(id,subject,false);
        if (limit<1 || limit>60) throw new IllegalArgumentException("Invalid sample limit");
        if (key!=null && store.children(id).stream().noneMatch(child -> child.serviceKey().equals(key)))
            throw new ReleaseException(NOT_FOUND,"SERVICE_NOT_FOUND");
        return runtime.report(group,key,limit);
    }

    private void requireLiveSource(ReleaseGroup group) {
        if (group.snapshotExpiresAt() == null || !clock.instant().isBefore(group.snapshotExpiresAt()))
            throw new ReleaseException(CONFLICT, "SNAPSHOT_EXPIRED");
    }

    public Receipt approve(UUID id, String subject, String key, Approve input) {
        var g = authorized(id, subject, true);
        return store.once(subject, key, List.of("approve", id, input), () -> {
            if (g.status() != AWAITING_APPROVAL || g.manifestVersion() != input.manifestVersion())
                throw new ReleaseException(CONFLICT, "STALE_RELEASE");
            requireLiveSource(g);
            if (input.rollout() && !rolloutEnabled) throw new ReleaseException(CONFLICT, "ROLLOUT_DISABLED");
            var proposal = store.proposal(g);
            var draft = proposal.draft();
            if (!g.source().equals(draft.source())) throw new ReleaseException(CONFLICT, "SOURCE_MISMATCH");
            var approval = input.validate(id, g.environment(), draft);
            var reuse = reusePlanner.plan(g,proposal,approval,input.reuseFromGroupId());
            requireLiveSource(g);
            var status = store.approve(g, approval, reuse);
            notifyGroup(g, "ReleaseApprovedEvent", approval.selectedServices());
            return new Receipt(id, status, g.manifestVersion());
        });
    }

    public Receipt cancel(UUID id, String subject, String key) {
        var g = authorized(id, subject, true);
        return store.once(subject, key, List.of("cancel", id), () -> {
            if (g.status() == CANCELLED || g.status() == CANCEL_REQUESTED)
                return new Receipt(id, g.status(), g.manifestVersion());
            if (g.status()==BUILD_SUCCEEDED || g.status()==PARTIALLY_FAILED)
                return control(g,subject,GroupRolloutControl.Operation.CANCEL,null);
            if (g.status()==COMPLETED) throw new ReleaseException(CONFLICT, "RELEASE_COMPLETED");
            outbox.cancelPendingForDeployment(g.coordinatorId());
            for (var src : store.sources(id)) {
                outbox.cancelPendingForDeployment(src.fetchDeploymentId());
            }
            var running = store.cancelChildren(id);
            for (var attempt : running) {
                var ref = new BuildGroupRef(id, attempt.key(), g.manifestVersion(), g.fetchCommandId());
                var cancel = new BuildCancelRequestedEvent(attempt.job(), attempt.deployment(), attempt.stage(), ref);
                outbox.enqueue(UUID.randomUUID(), attempt.deployment(), attempt.stage(), KafkaTopics.GROUP_BUILD_EVENTS,
                        attempt.deployment().toString(), "BuildCancelRequestedEvent", cancel);
            }
            var status = running.isEmpty() ? CANCELLED : CANCEL_REQUESTED;
            store.transition(g, status, null);
            return new Receipt(id, status, g.manifestVersion());
        });
    }

    public Receipt retryRollback(UUID id, String subject, String key, long revision) {
        var group = authorized(id,subject,true);
        if (revision<1) throw new IllegalArgumentException("Missing failed revision");
        return store.once(subject,key,List.of("retry-rollback",id,revision),
                () -> control(group,subject,GroupRolloutControl.Operation.RETRY_ROLLBACK,revision));
    }

    private Receipt control(ReleaseGroup group, String subject, GroupRolloutControl.Operation op, Long revision) {
        var current = store.rollout(group.id());
        if ((group.status()!=BUILD_SUCCEEDED && group.status()!=PARTIALLY_FAILED) || current==null)
            throw new ReleaseException(CONFLICT,"ROLLOUT_NOT_ACTIVE");
        if (op==GroupRolloutControl.Operation.CANCEL) {
            if (current.phase()!=Phase.STARTING && current.phase()!=Phase.SWITCHING)
                throw new ReleaseException(CONFLICT,"ROLLOUT_NOT_ACTIVE");
        } else if (current.phase()!=Phase.ROLLBACK_FAILED || current.revision()!=revision) {
            throw new ReleaseException(CONFLICT,"STALE_ROLLBACK");
        }
        var request = new GroupRolloutControl(UUID.randomUUID(),current.commandId(),group.id(),group.projectId(),
                group.environment(),group.manifestVersion(),op,current.revision());
        UUID requestId = store.requestControl(request,subject);
        if (requestId.equals(request.requestId()))
            outbox.enqueue(requestId,group.coordinatorId(),group.stageId(),KafkaTopics.GROUP_ROLLOUT_CONTROLS,
                    group.id().toString(),"GroupRolloutControl",request);
        return new Receipt(group.id(),group.status(),group.manifestVersion(),requestId);
    }

    public Receipt retry(UUID id, String subject, String key, String service) {
        var g = authorized(id, subject, true);
        return store.once(subject, key, List.of("retry", id, service), () -> {
            var approval = store.approval(g);
            if ((g.status() != FAILED && g.status() != BUILD_FAILED && g.status() != PARTIALLY_FAILED)
                    || approval == null || !approval.selectedServices().contains(service))
                throw new ReleaseException(CONFLICT, "RETRY_NOT_ALLOWED");
            var activeRollout = store.rollout(id);
            if (activeRollout != null && (activeRollout.phase() == Phase.STARTING
                    || activeRollout.phase() == Phase.SWITCHING
                    || activeRollout.phase() == Phase.ROLLING_BACK))
                throw new ReleaseException(CONFLICT, "RETRY_NOT_ALLOWED");
            requireLiveSource(g);
            if (!store.retry(g, service)) throw new ReleaseException(CONFLICT, "RETRY_NOT_ALLOWED");
            store.transition(g, APPROVED, null);
            notifyGroup(g, "ReleaseServiceRetryRequestedEvent", List.of(service));
            return new Receipt(id, APPROVED, g.manifestVersion());
        });
    }

    private void notifyGroup(ReleaseGroup group, String type, List<String> services) {
        outbox.enqueue(UUID.randomUUID(), group.coordinatorId(), group.stageId(), KafkaTopics.RELEASE_GROUP_EVENTS,
                group.id().toString(), type, Map.of("releaseGroupId", group.id(),
                        "manifestVersion", group.manifestVersion(), "selectedServices", services));
    }
}
