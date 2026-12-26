package com.source2deploy.deploymentservice.infrastructure.persistence;

import com.source2deploy.deploymentservice.application.port.output.DeploymentOutboxPort;
import com.source2deploy.deploymentservice.domain.model.ReleaseGroup;
import com.source2deploy.deploymentservice.domain.model.ReleaseGroup.Child;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.build.ReleaseBuildProgressEvent;
import com.source2deploy.event.build.BuildGroupRef;
import com.source2deploy.event.build.ImageEvidence;
import com.source2deploy.event.manifest.ApprovedRelease;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.ManifestDependencies;
import com.source2deploy.event.manifest.ServiceDefinition;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

@Component
public class ReleaseBuildEvents {
    private final JdbcTemplate db;
    private final DeploymentOutboxPort outbox;
    private final boolean rolloutEnabled;

    public ReleaseBuildEvents(JdbcTemplate db, DeploymentOutboxPort outbox,
                              @Value("${RELEASE_ROLLOUT_ENABLED:false}") boolean rolloutEnabled) {
        this.db = db;
        this.outbox = outbox;
        this.rolloutEnabled = rolloutEnabled;
    }

    void progress(UUID groupId, ReleaseGroup.Status status, List<Child> children, UUID job, UUID stage) {
        var child = children.stream().filter(c -> job.equals(c.buildJobId())).findFirst().orElseThrow();
        var event = new ReleaseBuildProgressEvent(groupId, child.deploymentId(), child.serviceKey(), job,
                child.attempt(), child.status(), status.name(), ReleaseGroup.counts(children), ReleaseGroup.blockers(children));
        outbox.enqueue(UUID.randomUUID(), child.deploymentId(), stage, KafkaTopics.RELEASE_GROUP_EVENTS,
                groupId.toString(), "ReleaseBuildProgressEvent", event);
    }

    /**
     * Computes the self-contained subset of selected services that succeeded build and have no
     * build or required startup dependency on any failed, blocked, or excluded service.
     */
    static Set<String> eligibleForRelease(ApprovedRelease approval, List<Child> children) {
        var selected = Set.copyOf(approval.selectedServices());
        var succeeded = children.stream()
                .filter(c -> "BUILD_SUCCEEDED".equals(c.status()))
                .map(Child::serviceKey)
                .collect(Collectors.toSet());
        var excluded = new HashSet<String>(selected);
        excluded.removeAll(succeeded);
        var services = approval.manifest().services().stream()
                .filter(s -> selected.contains(s.serviceKey()))
                .toList();
        boolean changed;
        do {
            changed = false;
            for (var service : services) {
                if (excluded.contains(service.serviceKey())) continue;
                boolean blocked = service.buildDependsOn().stream().anyMatch(excluded::contains)
                        || ManifestDependencies.waits(service).stream().anyMatch(excluded::contains);
                if (blocked) changed |= excluded.add(service.serviceKey());
            }
        } while (changed);
        var eligible = new TreeSet<>(selected);
        eligible.removeAll(excluded);
        return Set.copyOf(eligible);
    }

    void infrastructure(ReleaseGroup group, ApprovedRelease approval, List<Child> children) {
        if (!rolloutEnabled || !approval.rollout()
                || !group.id().equals(approval.releaseGroupId()) || !group.environment().equals(approval.environment())
                || !group.source().equals(approval.manifest().source())
                || group.manifestVersion() != approval.manifest().manifestVersion()) return;

        Set<String> eligible = eligibleForRelease(approval, children);
        if (eligible.isEmpty()) return;
        if (approval.failurePolicy() == ApprovedRelease.FailurePolicy.ALL_OR_NOTHING
                && (!eligible.equals(Set.copyOf(approval.selectedServices())) || eligible.size() != children.size())) {
            return;
        }
        var images = children.stream()
                .filter(c -> "BUILD_SUCCEEDED".equals(c.status()) && eligible.contains(c.serviceKey()))
                .collect(Collectors.toMap(Child::serviceKey, Child::image));
        if (!images.keySet().equals(eligible)) return;
        UUID commandId = UUID.randomUUID();
        int created = db.update("""
                insert into release_transitions(release_group_id,manifest_version,transition,command_id)
                values (?,?,'REQUEST_INFRASTRUCTURE',?) on conflict do nothing
                """, group.id(), group.manifestVersion(), commandId);
        if (created == 0) return;
        var jobs = children.stream()
                .filter(c -> eligible.contains(c.serviceKey()))
                .collect(Collectors.toMap(Child::serviceKey, Child::buildJobId));
        var workloads = approval.manifest().services().stream()
                .filter(service -> images.containsKey(service.serviceKey()))
                .collect(Collectors.toMap(ServiceDefinition::serviceKey, service -> {
                    var serviceSource = approval.manifest().sourceFor(service);
                    return GroupInfrastructureRequestedEvent.Workload.from(service, new ImageEvidence.Origin(
                            jobs.get(service.serviceKey()), new BuildGroupRef(group.id(), service.serviceKey(),
                            group.manifestVersion(), serviceSource.sourceSnapshotId()), serviceSource));
                }));
        var command = new GroupInfrastructureRequestedEvent(commandId, group.id(), group.manifestVersion(),
                group.projectId(), group.environment(), images, workloads);
        outbox.enqueue(commandId, group.coordinatorId(), group.stageId(), KafkaTopics.GROUP_INFRASTRUCTURE_EVENTS,
                group.id().toString(), "GroupInfrastructureRequestedEvent", command);
    }
}
