package com.source2deploy.deploymentservice.infrastructure.persistence;

import com.source2deploy.deploymentservice.domain.model.ReleaseGroup;
import com.source2deploy.event.build.BuildGroupRef;
import com.source2deploy.event.build.BuildRequestedEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static com.source2deploy.deploymentservice.domain.model.ReleaseGroup.Status.*;

/** Every state change is made with the group row locked in the caller's transaction. */
@Repository
public class ReleaseBuildStore {
    private final JdbcTemplate db;
    private final ReleaseStore releases;

    public ReleaseBuildStore(JdbcTemplate db, ReleaseStore releases) {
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

    public List<UUID> candidates(String trusted) {
        return db.queryForList("""
                select g.id from release_groups g join deployments c on c.id=g.coordinator_id
                where g.status in ('APPROVED','BUILDING')
                  and c.project_id::text || '@' || lower(c.commit_hash)=lower(?)
                  and exists (select 1 from deployments d where d.release_group_id=g.id
                              and d.service_key is not null and d.status='PENDING')
                order by g.updated_at,g.id for update of g skip locked
                """, UUID.class, trusted);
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
    }

    public void expirePending(ReleaseGroup group) {
        db.update("""
                update deployments set status='FAILED',error_code='SNAPSHOT_EXPIRED',completed_at=now(),updated_at=now()
                where release_group_id=? and service_key is not null and status='PENDING'
                """, group.id());
        aggregate(group);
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

    public void finish(Result result, Instant now) {
        var ref = result.ref();
        var group = releases.lockGroup(ref.releaseGroupId()).orElse(null);
        if (group == null || (group.status() != BUILDING && group.status() != CANCEL_REQUESTED)
                || !group.projectId().equals(result.project()) || group.manifestVersion() != ref.manifestVersion()
                || !group.fetchCommandId().equals(ref.sourceSnapshotId())) return;

        var deadlines = db.queryForList("""
                select a.deadline_at from release_build_attempts a join deployments d on d.id=a.deployment_id
                where d.release_group_id=? and d.id=? and d.service_key=? and d.build_job_id=a.job_id
                  and a.job_id=? and a.stage_execution_id=? and a.manifest_version=?
                  and a.status in ('DISPATCHED','BUILDING') and d.status in ('BUILDING','CANCEL_REQUESTED')
                """, Timestamp.class, group.id(), result.deployment(), ref.serviceKey(), result.job(),
                result.stage(), ref.manifestVersion());
        if (deadlines.isEmpty()) return;

        String error = result.error();
        if (error == null && !BuildGroupRef.tag(group.commitHash(), result.job()).equals(result.tag()))
            error = "INVALID_IMAGE_RESULT";
        if (!now.isBefore(deadlines.getFirst().toInstant())) error = "BUILD_TIMEOUT";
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
        aggregate(group);
    }

    private void aggregate(ReleaseGroup group) {
        var children = releases.children(group.id());
        if (children.stream().anyMatch(c -> c.status().equals("BUILDING") || c.status().equals("PENDING")
                || c.status().equals("CANCEL_REQUESTED"))) return;
        if (group.status() == CANCEL_REQUESTED) {
            releases.transition(group, CANCELLED, null);
        } else if (children.stream().allMatch(c -> c.status().equals("BUILD_SUCCEEDED"))) {
            releases.transition(group, BUILD_SUCCEEDED, null);
        } else {
            releases.transition(group, BUILD_FAILED, "SERVICE_BUILD_FAILED");
        }
    }
}
