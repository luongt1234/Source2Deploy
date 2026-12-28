package com.source2deploy.deploymentservice.application.service;

import com.source2deploy.deploymentservice.application.port.output.DeploymentOutboxPort;
import com.source2deploy.deploymentservice.domain.model.ReleaseGroup;
import com.source2deploy.deploymentservice.infrastructure.persistence.ReleaseBuildStore;
import com.source2deploy.deploymentservice.infrastructure.persistence.ReleaseStore;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.analysis.BuildPlanDto;
import com.source2deploy.event.build.BuildGroupRef;
import com.source2deploy.event.build.BuildRequestedEvent;
import com.source2deploy.event.manifest.ServiceDefinition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Poll approved snapshots directly so a restart or a missed notification cannot strand pending work. */
@Service
public class ReleaseBuildScheduler {
    private final ReleaseStore releases;
    private final ReleaseBuildStore builds;
    private final DeploymentOutboxPort outbox;
    private final TransactionTemplate transactions;
    private final Clock clock;
    private final String trusted;
    private final int capacity;
    private final Duration timeout;

    public ReleaseBuildScheduler(ReleaseStore releases, ReleaseBuildStore builds, DeploymentOutboxPort outbox,
                                 TransactionTemplate transactions, Clock clock,
                                 @Value("${RELEASE_BUILD_TRUSTED_SOURCE:}") String trusted,
                                 @Value("${RELEASE_BUILD_CAPACITY:1}") int capacity,
                                 @Value("${deployment.timeout.stage-minutes:15}") long minutes) {
        if (capacity < 1 || minutes < 1) throw new IllegalArgumentException("Positive capacity and timeout required");
        this.releases = releases;
        this.builds = builds;
        this.outbox = outbox;
        this.transactions = transactions;
        this.clock = clock;
        this.trusted = trusted;
        this.capacity = capacity;
        this.timeout = Duration.ofMinutes(minutes);
    }

    @Scheduled(fixedDelayString = "${release.build.poll-ms:1000}")
    public void poll() {
        dispatch();
    }

    public int dispatch() {
        return transactions.execute(tx -> {
            if (!builds.acquireCapacityLock()) return 0;
            var now = clock.instant();
            builds.expireAttempts(now);
            if (trusted.isBlank()) return 0;
            int free = capacity - builds.activeCount();
            if (free <= 0) return 0;
            int sent = 0;
            for (UUID id : builds.candidates()) {
                if (sent >= free) break;
                var group = releases.byId(id, true);
                if (!now.isBefore(group.snapshotExpiresAt())) {
                    builds.expirePending(group);
                    continue;
                }
                sent += reserve(group, now, free - sent);
            }
            return sent;
        });
    }

    private int reserve(ReleaseGroup group, Instant now, int free) {
        var approval = releases.approval(group);
        if (approval == null || !approval.manifest().source().equals(group.source())
                || approval.manifest().manifestVersion() != group.manifestVersion()) return 0;
        var children = releases.children(group.id());
        var childSources = releases.childSources(group.id()).stream()
                .collect(Collectors.toMap(ReleaseStore.ChildSource::serviceKey, Function.identity()));
        int active = (int) children.stream().filter(child -> "BUILDING".equals(child.status())).count();
        int available = Math.min(free, approval.maxParallelBuilds() - active);
        if (available <= 0) return 0;
        var plans = approval.manifest().services().stream()
                .collect(Collectors.toMap(ServiceDefinition::serviceKey, Function.identity()));
        var images = children.stream().filter(c -> "BUILD_SUCCEEDED".equals(c.status()))
                .collect(Collectors.toMap(ReleaseGroup.Child::serviceKey, ReleaseGroup.Child::image));
        int sent = 0;
        for (var child : children) {
            if (sent == available) break;
            if (!child.status().equals("PENDING") || !approval.selectedServices().contains(child.serviceKey())) continue;
            var src = childSources.get(child.serviceKey());
            if (src == null || !BuildGroupRef.trusted(trusted, group.projectId(), src.commitHash())) continue;
            var service = plans.get(child.serviceKey());
            if (!images.keySet().containsAll(service.buildDependsOn())) continue;
            var inputs = service.imageInputs().entrySet().stream()
                    .collect(Collectors.toMap(entry -> entry.getKey(), entry -> images.get(entry.getValue())));
            var plan = service.buildPlan();
            var ref = new BuildGroupRef(group.id(), child.serviceKey(), group.manifestVersion(), src.sourceSnapshotId());
            Instant deadline = now.plus(timeout);
            if (deadline.isAfter(group.snapshotExpiresAt())) deadline = group.snapshotExpiresAt();
            var command = new BuildRequestedEvent(UUID.randomUUID(), child.deploymentId(), UUID.randomUUID(),
                    group.projectId(), src.sourceSnapshotId(), src.repositoryUrl(), src.branch(), src.commitHash(),
                    src.storagePath(), plan.dockerfilePath(), buildTool(plan), plan, now, src.checksum(),
                    src.size(), deadline, group.owner(), ref, inputs);
            builds.reserve(command);
            outbox.enqueue(command.buildJobId(), child.deploymentId(), command.stageExecutionId(),
                    KafkaTopics.GROUP_BUILD_EVENTS, child.deploymentId().toString(), "BuildRequestedEvent", command);
            sent++;
        }
        if (sent > 0) releases.transition(group, ReleaseGroup.Status.BUILDING, null);
        return sent;
    }

    private static String buildTool(BuildPlanDto plan) {
        var config = plan.buildConfiguration();
        if (config == null) return "docker";
        String build = config.buildCommand();
        if (build.startsWith("gradle ") || build.startsWith("./gradlew ")) return "gradle";
        if (build.startsWith("mvn ") || build.startsWith("./mvnw ")) return "maven";
        return config.buildArgs().getOrDefault("PACKAGE_MANAGER", "pip");
    }
}
