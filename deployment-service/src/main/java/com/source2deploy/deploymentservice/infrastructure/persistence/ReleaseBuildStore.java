package com.source2deploy.deploymentservice.infrastructure.persistence;

import com.source2deploy.deploymentservice.domain.model.ReleaseGroup;
import com.source2deploy.deploymentservice.domain.model.ReleaseGroup.Child;
import com.source2deploy.event.manifest.ApprovedRelease;
import com.source2deploy.event.build.BuildGroupRef;
import com.source2deploy.event.build.BuildRequestedEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import static com.source2deploy.deploymentservice.domain.model.ReleaseGroup.Status.*;

/** Every state change is made with the group row locked in the caller's transaction. */
@Repository
public class ReleaseBuildStore {
    private final JdbcTemplate db;
    private final ReleaseStore releases;
    private final ReleaseBuildEvents events;

    public ReleaseBuildStore(JdbcTemplate db, ReleaseStore releases, ReleaseBuildEvents events) {
        this.events = events;
        this.db = db;
        this.releases = releases;
    }

    public boolean acquireCapacityLock() {
        // Serialize the global slot count and reservation across scheduler replicas.
        return Boolean.TRUE.equals(db.queryForObject(
                "select pg_try_advisory_xact_lock(74205, 1)", Boolean.class));
    }

    public int activeCount() {
        return db.queryForObject("""
                select count(*) from release_build_attempts where status in ('DISPATCHED','BUILDING')
                """, Integer.class);
    }

    public List<UUID> candidates() {
        return db.queryForList("""
                select g.id from release_groups g
                where g.status in ('APPROVED','BUILDING')
                  and exists (select 1 from deployments d where d.release_group_id=g.id
                              and d.service_key is not null and d.status='PENDING')
                order by g.updated_at,g.id for update of g skip locked
                """, UUID.class);
    }

    public void reserve(BuildRequestedEvent command) {
        int updated = db.update("""
                update deployments set status='BUILDING',build_job_id=?,build_tool=?,updated_at=now()
                where id=? and status='PENDING' and service_key=? and release_group_id=?
                    and manifest_version=? and source_snapshot_id=?
                """, command.buildJobId(), command.buildTool(), command.deploymentId(), command.group().serviceKey(),
                command.group().releaseGroupId(), command.group().manifestVersion(), command.sourceSnapshotId());
        if (updated != 1) throw new IllegalStateException("Release child changed during reservation");
        db.update("""
                insert into release_build_attempts(job_id,deployment_id,stage_execution_id,attempt,status,
                                                    manifest_version,deadline_at)
                select ?,?,?,coalesce(max(attempt),0)+1,'DISPATCHED',?,?
                from release_build_attempts where deployment_id=?
                """, command.buildJobId(), command.deploymentId(), command.stageExecutionId(),
                command.group().manifestVersion(), Timestamp.from(command.deadlineAt()), command.deploymentId());
        events.progress(command.group().releaseGroupId(), BUILDING, releases.children(command.group().releaseGroupId()),
                command.buildJobId(), command.stageExecutionId());
    }

    public void expirePending(ReleaseGroup group) {
        db.update("""
                update deployments set status='FAILED',error_code='SNAPSHOT_EXPIRED',completed_at=now(),updated_at=now()
                where release_group_id=? and service_key is not null and status='PENDING'
                """, group.id());
        aggregate(group, null);
    }

    public record Result(BuildGroupRef ref, UUID project, UUID deployment, UUID stage, UUID job,
                         String repository, String tag, String digest, String error) {}

    public void expireAttempts(Instant now) {
        var expired = db.query("""
                select g.id,d.project_id,d.service_key,d.source_snapshot_id,d.id,a.stage_execution_id,
                       a.job_id,a.manifest_version
                from release_build_attempts a join deployments d on d.id=a.deployment_id
                    join release_groups g on g.id=d.release_group_id
                where a.status in ('DISPATCHED','BUILDING') and a.deadline_at<=?
                order by a.deadline_at limit 100 for update of g skip locked
                """, (r, i) -> new Result(new BuildGroupRef(r.getObject(1, UUID.class), r.getString(3),
                        r.getLong(8), r.getObject(4, UUID.class)), r.getObject(2, UUID.class), r.getObject(5, UUID.class),
                        r.getObject(6, UUID.class), r.getObject(7, UUID.class), null, null, null, "BUILD_TIMEOUT"),
                Timestamp.from(now));
        for (var attempt : expired) finish(attempt, now);
    }

    public void accept(UUID eventId, String type, Result result, Instant now) {
        int claimed = db.update("""
                insert into deployment_inbox_events(id,consumer_name,event_id,deployment_id,event_type,outcome)
                values (?,'release-build-results',?,?,?,'PROCESSING')
                on conflict (consumer_name,event_id) do nothing
                """, UUID.randomUUID(), eventId, result.deployment(), type);
        if (claimed == 0) return;
        boolean applied = finish(result, now);
        db.update("""
                update deployment_inbox_events set outcome=? where consumer_name='release-build-results' and event_id=?
                """, applied ? "APPLIED" : "IGNORED", eventId);
    }

    private record AttemptCheck(Instant deadline, UUID snapshotId, String commitHash) {}

    private boolean finish(Result result, Instant now) {
        var ref = result.ref();
        var group = releases.lockGroup(ref.releaseGroupId()).orElse(null);
        if (group == null || (group.status() != BUILDING && group.status() != CANCEL_REQUESTED)
                || !group.projectId().equals(result.project()) || group.manifestVersion() != ref.manifestVersion())
            return false;

        var checks = db.query("""
                select a.deadline_at, d.source_snapshot_id, d.commit_hash
                from release_build_attempts a join deployments d on d.id=a.deployment_id
                where d.release_group_id=? and d.id=? and d.service_key=? and d.build_job_id=a.job_id
                  and a.job_id=? and a.stage_execution_id=? and a.manifest_version=?
                  and a.status in ('DISPATCHED','BUILDING') and d.status in ('BUILDING','CANCEL_REQUESTED')
                """, (r, i) -> new AttemptCheck(r.getTimestamp(1).toInstant(),
                        r.getObject(2, UUID.class), r.getString(3)),
                group.id(), result.deployment(), ref.serviceKey(), result.job(),
                result.stage(), ref.manifestVersion());
        if (checks.isEmpty()) return false;
        var check = checks.getFirst();
        if (!ref.sourceSnapshotId().equals(check.snapshotId())) return false;

        String error = result.error();
        if (error == null && !BuildGroupRef.tag(check.commitHash(), result.job()).equals(result.tag()))
            error = "INVALID_IMAGE_RESULT";
        if (!now.isBefore(check.deadline())) error = "BUILD_TIMEOUT";
        if (group.status() == CANCEL_REQUESTED) error = "BUILD_CANCELLED";
        boolean success = error == null;
        String status = group.status() == CANCEL_REQUESTED ? "CANCELLED" : success ? "BUILD_SUCCEEDED" : "FAILED";
        String repository = success ? result.repository() : null;
        String tag = success ? result.tag() : null;
        String digest = success ? result.digest() : null;
        db.update("""
                update release_build_attempts set status=?,completed_at=now(),error_code=?,
                    image_repository=?,image_tag=?,image_digest=? where job_id=?
                """, status, error, repository, tag, digest, result.job());
        db.update("""
                update deployments set status=?,updated_at=now(),completed_at=now(),error_code=?,
                    image_repository=?,image_tag=?,image_digest=? where id=?
                """, status, error, repository, tag, digest, result.deployment());
        aggregate(group, result);
        return true;
    }

    private void aggregate(ReleaseGroup group, Result result) {
        var approval = releases.approval(group);
        var children = releases.children(group.id());
        if (group.status() != CANCEL_REQUESTED && reconcile(approval, children))
            children = releases.children(group.id());

        var status = group.status();
        if (children.stream().noneMatch(c -> c.status().equals("BUILDING") || c.status().equals("PENDING")
                || c.status().equals("CANCEL_REQUESTED"))) {
            if (status == CANCEL_REQUESTED) status = CANCELLED;
            else if (!children.isEmpty() && children.stream().allMatch(c -> c.status().equals("BUILD_SUCCEEDED")))
                status = BUILD_SUCCEEDED;
            else if (approval != null && approval.failurePolicy() == ApprovedRelease.FailurePolicy.PARTIAL
                    && !ReleaseBuildEvents.eligibleForRelease(approval, children).isEmpty())
                status = PARTIALLY_FAILED;
            else status = BUILD_FAILED;
            String errorCode = switch (status) {
                case BUILD_FAILED -> "SERVICE_BUILD_FAILED";
                case PARTIALLY_FAILED -> "PARTIAL_SERVICE_BUILD_FAILED";
                default -> null;
            };
            releases.transition(group, status, errorCode);
            if (status == BUILD_SUCCEEDED || status == PARTIALLY_FAILED)
                events.infrastructure(group, approval, children);
        }
        if (result != null) events.progress(group.id(), status, children, result.job(), result.stage());
    }

    /** Propagate failures through the build DAG. A retry opens a blocked child only once all inputs exist. */
    private boolean reconcile(ApprovedRelease approval, List<Child> children) {
        var ready = new HashSet<String>();
        var blocked = new HashSet<String>();
        for (var child : children) {
            if ("BUILD_SUCCEEDED".equals(child.status())) ready.add(child.serviceKey());
            if ("FAILED".equals(child.status())) blocked.add(child.serviceKey());
        }
        var plans = approval.manifest().services();
        boolean changed;
        do {
            changed = false;
            for (var plan : plans) {
                if (plan.buildDependsOn().stream().anyMatch(blocked::contains))
                    changed |= blocked.add(plan.serviceKey());
            }
        } while (changed);

        int updated = 0;
        for (var child : children) {
            if ("PENDING".equals(child.status()) && blocked.contains(child.serviceKey())) {
                updated += db.update("""
                        update deployments set status='BLOCKED',error_code='DEPENDENCY_FAILED',updated_at=now()
                        where id=? and status='PENDING'
                        """, child.deploymentId());
            } else if ("BLOCKED".equals(child.status())) {
                var plan = plans.stream().filter(p -> p.serviceKey().equals(child.serviceKey())).findFirst().orElseThrow();
                if (ready.containsAll(plan.buildDependsOn()))
                    updated += db.update("""
                            update deployments set status='PENDING',error_code=null,updated_at=now()
                            where id=? and status='BLOCKED'
                            """, child.deploymentId());
            }
        }
        return updated > 0;
    }
}
