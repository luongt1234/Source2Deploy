package com.source2deploy.deploymentservice.infrastructure.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.deploymentservice.domain.exception.ReleaseException;
import com.source2deploy.deploymentservice.domain.model.ReleaseGroup;
import com.source2deploy.deploymentservice.domain.model.ReleaseGroup.*;
import com.source2deploy.deploymentservice.domain.model.ReleasePolicy.Create;
import com.source2deploy.event.manifest.*;
import com.source2deploy.event.source.SourceFetchedEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static com.source2deploy.deploymentservice.domain.exception.ReleaseException.Reason.*;

/** Group writes use the same transaction and DataSource as the deployment outbox. */
@Repository
public class ReleaseStore {
    private final JdbcTemplate db;
    private final ObjectMapper json;

    public ReleaseStore(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot serialize release", ex);
        }
    }

    private <T> T decode(String value, Class<T> type) {
        try {
            return json.readValue(value, type);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid stored release", ex);
        }
    }

    public void requireGrant(UUID project, String environment, String owner, String repository) {
        if (owner == null || owner.isBlank() || db.queryForList("""
                select 1 from release_project_grants where project_id=? and environment=?
                  and principal=? and repository_url=? for share
                """, Integer.class, project, environment, owner, repository).isEmpty())
            throw new ReleaseException(FORBIDDEN, "RELEASE_FORBIDDEN");
    }

    public Receipt once(String principal, String key, Object command, Supplier<Receipt> execute) {
        if (key == null || key.isBlank() || key.length() > 128)
            throw new IllegalArgumentException("Idempotency-Key is required");
        String request = encode(command);
        int claimed = db.update("""
                insert into release_commands(principal,idempotency_key,request_json)
                values (?,?,?::jsonb) on conflict do nothing
                """, principal, key, request);
        if (claimed == 0) {
            var previous = db.queryForList("""
                    select result_json from release_commands
                    where principal=? and idempotency_key=? and request_json=?::jsonb
                    """, String.class, principal, key, request);
            if (previous.isEmpty()) throw new ReleaseException(CONFLICT, "IDEMPOTENCY_CONFLICT");
            return decode(previous.getFirst(), Receipt.class);
        }
        var result = execute.get();
        db.update("update release_commands set result_json=? where principal=? and idempotency_key=?",
                encode(result), principal, key);
        return result;
    }

    public void create(UUID id, UUID coordinator, UUID stage, UUID command, String owner, Create input, Instant deadline) {
        db.update("""
                insert into release_groups(id,project_id,coordinator_id,status,stage_id,fetch_command_id,deadline_at)
                values (?,?,?,'FETCHING_SOURCE',?,?,?)
                """, id, input.projectId(), coordinator, stage, command, Timestamp.from(deadline));
        db.update("""
                insert into deployments(id,project_id,repository_url,branch,commit_hash,environment,created_by,
                                        workflow_version,status,release_group_id)
                values (?,?,?,?,?,?,?,3,'FETCHING_SOURCE',?)
                """, coordinator, input.projectId(), input.repositoryUrl(), input.branch(), input.commitHash(),
                input.environment(), owner, id);
    }

    public List<GroupSource> createPolyrepo(UUID id, UUID coordinator, UUID stage, String owner, Create input, Instant deadline) {
        var ordered = input.sources().stream()
                .sorted(Comparator.comparing(com.source2deploy.deploymentservice.domain.model.ReleasePolicy.SourceInput::sourceKey))
                .toList();
        var primary = ordered.getFirst();
        UUID coordinatorFetchPlaceholder = UUID.randomUUID();
        db.update("""
                insert into release_groups(id,project_id,coordinator_id,status,stage_id,fetch_command_id,deadline_at)
                values (?,?,?,'FETCHING_SOURCE',?,?,?)
                """, id, input.projectId(), coordinator, stage, coordinatorFetchPlaceholder, Timestamp.from(deadline));
        db.update("""
                insert into deployments(id,project_id,repository_url,branch,commit_hash,environment,created_by,
                                        workflow_version,status,release_group_id)
                values (?,?,?,?,?,?,?,3,'FETCHING_SOURCE',?)
                """, coordinator, input.projectId(), primary.repositoryUrl(), primary.branch(), primary.commitHash(),
                input.environment(), owner, id);

        var created = new ArrayList<GroupSource>();
        for (var src : ordered) {
            UUID rowId = UUID.randomUUID();
            UUID fetchDep = UUID.randomUUID();
            UUID srcStage = UUID.randomUUID();
            UUID fetchCmd = UUID.randomUUID();
            db.update("""
                    insert into deployments(id,project_id,repository_url,branch,commit_hash,environment,created_by,
                                            workflow_version,status)
                    values (?,?,?,?,?,?,?,3,'FETCHING_SOURCE')
                    """, fetchDep, input.projectId(), src.repositoryUrl(), src.branch(), src.commitHash(),
                    input.environment(), owner);
            db.update("""
                    insert into release_group_sources(id,release_group_id,source_key,repository_url,branch,
                        requested_commit_hash,fetch_deployment_id,stage_id,fetch_command_id,status)
                    values (?,?,?,?,?,?,?,?,?,'FETCHING_SOURCE')
                    """, rowId, id, src.sourceKey(), src.repositoryUrl(), src.branch(), src.commitHash(),
                    fetchDep, srcStage, fetchCmd);
            created.add(new GroupSource(rowId, id, src.sourceKey(), src.repositoryUrl(), src.branch(),
                    src.commitHash(), fetchDep, srcStage, fetchCmd, null, "FETCHING_SOURCE",
                    null, null, null, null, null, null, null));
        }
        return List.copyOf(created);
    }

    public List<GroupSource> sources(UUID groupId) {
        return db.query("""
                select id,release_group_id,source_key,repository_url,branch,requested_commit_hash,
                       fetch_deployment_id,stage_id,fetch_command_id,analysis_command_id,status,
                       commit_hash,storage_path,archive_checksum,archive_size,snapshot_expires_at,
                       proposal_json,error_code
                from release_group_sources where release_group_id=? order by source_key
                """, this::mapGroupSource, groupId);
    }

    public Optional<GroupSource> sourceByFetchDeployment(UUID fetchDeploymentId) {
        return db.query("""
                select id,release_group_id,source_key,repository_url,branch,requested_commit_hash,
                       fetch_deployment_id,stage_id,fetch_command_id,analysis_command_id,status,
                       commit_hash,storage_path,archive_checksum,archive_size,snapshot_expires_at,
                       proposal_json,error_code
                from release_group_sources where fetch_deployment_id=?
                """, this::mapGroupSource, fetchDeploymentId).stream().findFirst();
    }

    private GroupSource mapGroupSource(java.sql.ResultSet r, int i) throws java.sql.SQLException {
        Timestamp expires = r.getTimestamp("snapshot_expires_at");
        return new GroupSource(idAt(r, "id"), idAt(r, "release_group_id"), r.getString("source_key"),
                r.getString("repository_url"), r.getString("branch"), r.getString("requested_commit_hash"),
                idAt(r, "fetch_deployment_id"), idAt(r, "stage_id"), idAt(r, "fetch_command_id"),
                idAt(r, "analysis_command_id"), r.getString("status"), r.getString("commit_hash"),
                r.getString("storage_path"), r.getString("archive_checksum"), r.getObject("archive_size", Long.class),
                expires == null ? null : expires.toInstant(), r.getString("proposal_json"), r.getString("error_code"));
    }

    public void sourceAnalyzing(GroupSource src, SourceFetchedEvent event, ManifestAnalysisRef ref, Instant deadline) {
        db.update("""
                update deployments set source_snapshot_id=?,commit_hash=?,source_storage_path=?,archive_checksum=?,
                    archive_size=?,status='ANALYZING',updated_at=now() where id=?
                """, event.sourceSnapshotId(), event.commitHash(), event.storagePath(), event.archiveChecksum(),
                event.sizeBytes(), src.fetchDeploymentId());
        db.update("""
                update release_group_sources set status='ANALYZING',stage_id=?,analysis_command_id=?,
                    commit_hash=?,storage_path=?,archive_checksum=?,archive_size=?,snapshot_expires_at=?,updated_at=now()
                where id=?
                """, ref.stageExecutionId(), ref.commandId(), event.commitHash(), event.storagePath(),
                event.archiveChecksum(), event.sizeBytes(), Timestamp.from(event.expiresAt()), src.id());
        db.update("""
                update release_groups set deadline_at=?,updated_at=now() where id=? and status in ('FETCHING_SOURCE','ANALYZING')
                """, Timestamp.from(deadline), src.releaseGroupId());
    }

    public void sourceProposed(GroupSource src, ManifestProposedEvent proposal) {
        db.update("""
                update release_group_sources set status='PROPOSED',proposal_json=?,updated_at=now() where id=?
                """, encode(proposal), src.id());
        db.update("update deployments set status='COMPLETED',completed_at=now(),updated_at=now() where id=?",
                src.fetchDeploymentId());
    }

    public void sourceFailed(GroupSource src, String error) {
        db.update("""
                update release_group_sources set status='FAILED',error_code=?,updated_at=now() where id=?
                """, error, src.id());
        db.update("update deployments set status='FAILED',error_code=?,completed_at=now(),updated_at=now() where id=?",
                error, src.fetchDeploymentId());
    }

    public ManifestProposedEvent decodeProposal(String raw) {
        return decode(raw, ManifestProposedEvent.class);
    }

    public void proposePolyrepo(ReleaseGroup g, ManifestProposedEvent merged, GroupSource primary, Instant minExpiresAt) {
        long version = merged.draft().manifestVersion();
        db.update("""
                update deployments set source_snapshot_id=?,commit_hash=?,source_storage_path=?,archive_checksum=?,
                    archive_size=?,updated_at=now() where id=?
                """, primary.fetchCommandId(), primary.commitHash(), primary.storagePath(),
                primary.checksum(), primary.size(), g.coordinatorId());
        db.update("""
                update release_groups set fetch_command_id=?,manifest_version=?,snapshot_expires_at=? where id=?
                """, primary.fetchCommandId(), version, Timestamp.from(minExpiresAt), g.id());
        db.update("insert into release_manifests(release_group_id,manifest_version,proposal_json) values (?,?,?)",
                g.id(), version, encode(merged));
        transition(g, Status.AWAITING_APPROVAL, null);
    }

    public Optional<ReleaseGroup> lockCoordinator(UUID coordinator) {
        return find("g.coordinator_id=?", coordinator, true);
    }

    public Optional<ReleaseGroup> lockGroup(UUID id) {
        return find("g.id=?", id, true);
    }

    public ReleaseGroup byId(UUID id, boolean lock) {
        return find("g.id=?", id, lock).orElseThrow(() -> new ReleaseException(NOT_FOUND, "RELEASE_NOT_FOUND"));
    }

    private Optional<ReleaseGroup> find(String condition, UUID id, boolean lock) {
        String sql = """
                select g.*,d.project_id,d.created_by,d.environment,d.repository_url,d.branch,
                       d.commit_hash,d.source_storage_path,d.archive_checksum,d.archive_size
                from release_groups g join deployments d on g.coordinator_id=d.id where
                """ + condition + (lock ? " for update of g" : " for share of g");
        return db.query(sql, (r, i) -> {
            Timestamp expires = r.getTimestamp("snapshot_expires_at");
            return new ReleaseGroup(idAt(r, "id"), idAt(r, "coordinator_id"), Status.valueOf(r.getString("status")),
                    idAt(r, "stage_id"), idAt(r, "fetch_command_id"), idAt(r, "analysis_command_id"),
                    r.getObject("manifest_version", Long.class), expires == null ? null : expires.toInstant(),
                    r.getString("error_code"), idAt(r, "project_id"), r.getString("created_by"),
                    r.getString("environment"), r.getString("repository_url"), r.getString("branch"),
                    r.getString("commit_hash"), r.getString("source_storage_path"), r.getString("archive_checksum"),
                    r.getObject("archive_size", Long.class));
        }, id).stream().findFirst();
    }

    private static UUID idAt(java.sql.ResultSet row, String key) throws java.sql.SQLException {
        return row.getObject(key, UUID.class);
    }

    public void analyzing(ReleaseGroup g, SourceFetchedEvent source, ManifestAnalysisRef ref, Instant deadline) {
        db.update("""
                update deployments set source_snapshot_id=?,commit_hash=?,source_storage_path=?,archive_checksum=?,
                    archive_size=?,status='ANALYZING',updated_at=now() where id=?
                """, source.sourceSnapshotId(), source.commitHash(), source.storagePath(), source.archiveChecksum(),
                source.sizeBytes(), g.coordinatorId());
        db.update("""
                update release_groups set status='ANALYZING',stage_id=?,analysis_command_id=?,deadline_at=?,
                    snapshot_expires_at=?,version=version+1,updated_at=now() where id=?
                """, ref.stageExecutionId(), ref.commandId(), Timestamp.from(deadline), Timestamp.from(source.expiresAt()), g.id());
    }

    public void propose(ReleaseGroup g, ManifestProposedEvent proposal) {
        long version = proposal.draft().manifestVersion();
        db.update("insert into release_manifests(release_group_id,manifest_version,proposal_json) values (?,?,?)",
                g.id(), version, encode(proposal));
        db.update("update release_groups set manifest_version=? where id=?", version, g.id());
        transition(g, Status.AWAITING_APPROVAL, null);
    }

    public void transition(ReleaseGroup g, Status status, String error) {
        db.update("""
                update release_groups set status=?,error_code=?,deadline_at=null,version=version+1,updated_at=now()
                where id=?
                """, status.name(), error, g.id());
        if (g.status() == Status.FETCHING_SOURCE || g.status() == Status.ANALYZING) {
            String terminal = status == Status.AWAITING_APPROVAL ? "COMPLETED" : status.name();
            db.update("update deployments set status=?,error_code=?,completed_at=now(),updated_at=now() where id=?",
                    terminal, error, g.coordinatorId());
        }
    }

    public ManifestProposedEvent proposal(ReleaseGroup g) {
        if (g.manifestVersion() == null) return null;
        return decode(db.queryForObject("""
                select proposal_json from release_manifests where release_group_id=? and manifest_version=?
                """, String.class, g.id(), g.manifestVersion()), ManifestProposedEvent.class);
    }

    public ApprovedRelease approval(ReleaseGroup g) {
        return db.queryForList("select approved_json from release_approvals where release_group_id=?", String.class, g.id())
                .stream().map(value -> decode(value, ApprovedRelease.class)).findFirst().orElse(null);
    }

    public Optional<ReleaseGroup> baseline(UUID id, ReleaseGroup target) {
        // Check scope before reading any manifests or images. Completed build groups are immutable.
        if (db.queryForList("""
                select 1 from release_groups g join deployments d on d.id=g.coordinator_id
                where g.id=? and g.status='BUILD_SUCCEEDED' and d.project_id=? and d.environment=?
                    and d.created_by=? and d.repository_url=? and d.branch=?
                """,Integer.class,id,target.projectId(),target.environment(),target.owner(),
                target.repositoryUrl(),target.branch()).isEmpty()) return Optional.empty();
        return find("g.id=?",id,false);
    }

    public boolean matchesOrigin(ReleaseGroup group, Child child, UUID job) {
        return !db.queryForList("""
                select 1 from release_build_attempts a join deployments d on d.id=a.deployment_id
                where a.job_id=? and a.status='BUILD_SUCCEEDED' and d.build_job_id=a.job_id
                  and d.status='BUILD_SUCCEEDED' and d.project_id=? and d.service_key=? and d.created_by=?
                  and d.repository_url=? and d.branch=? and d.environment=?
                  and a.image_repository=? and a.image_digest=?
                """,Integer.class,job,group.projectId(),child.serviceKey(),group.owner(),group.repositoryUrl(),
                group.branch(),group.environment(),child.imageRepository(),child.imageDigest()).isEmpty();
    }

    public Reuse reuse(UUID id) {
        return db.queryForList("select reuse_json from release_approvals where release_group_id=? and reuse_json is not null",
                String.class,id).stream().map(value -> decode(value,Reuse.class)).findFirst().orElse(null);
    }

    public Status approve(ReleaseGroup g, ApprovedRelease approval, Reuse reuse) {
        db.update("""
                insert into release_approvals(release_group_id,manifest_version,approved_json,approved_by,reuse_json)
                values (?,?,?,?,?)
                """, g.id(), g.manifestVersion(), encode(approval), g.owner(), reuse==null ? null : encode(reuse));
        var polySources = approval.manifest().sources().isEmpty()
                ? Map.<UUID, GroupSource>of()
                : sources(g.id()).stream().collect(Collectors.toMap(GroupSource::fetchCommandId, Function.identity()));
        for (var service : approval.manifest().services()) {
            if (!approval.selectedServices().contains(service.serviceKey())) continue;
            var plan = service.buildPlan();
            if (polySources.isEmpty()) {
                db.update("""
                        insert into deployments(id,project_id,repository_url,branch,environment,created_by,workflow_version,
                            status,release_group_id,service_key,manifest_version,source_snapshot_id,commit_hash,
                            source_storage_path,archive_checksum,archive_size,build_plan_json,dockerfile_path,container_port)
                        select ?,project_id,repository_url,branch,environment,created_by,3,'PENDING',release_group_id,?,?,
                            source_snapshot_id,commit_hash,source_storage_path,archive_checksum,archive_size,?,?,?
                        from deployments where id=?
                        """, UUID.randomUUID(), service.serviceKey(), g.manifestVersion(), encode(plan),
                        plan.dockerfilePath(), plan.targetPort(), g.coordinatorId());
            } else {
                var src = polySources.get(plan.sourceSnapshotId());
                if (src == null) throw new IllegalStateException("Missing polyrepo source for " + service.serviceKey());
                db.update("""
                        insert into deployments(id,project_id,repository_url,branch,environment,created_by,workflow_version,
                            status,release_group_id,service_key,manifest_version,source_snapshot_id,commit_hash,
                            source_storage_path,archive_checksum,archive_size,build_plan_json,dockerfile_path,container_port)
                        values (?,?,?,?,?,?,3,'PENDING',?,?,?,?,?,?,?,?,?,?,?)
                        """, UUID.randomUUID(), g.projectId(), src.repositoryUrl(), src.branch(), g.environment(),
                        g.owner(), g.id(), service.serviceKey(), g.manifestVersion(), src.fetchCommandId(),
                        src.commitHash(), src.storagePath(), src.checksum(), src.size(), encode(plan),
                        plan.dockerfilePath(), plan.targetPort());
            }
        }
        if (reuse!=null) {
            for (var job : reuse.reusedJobs().entrySet()) {
                int updated = db.update("""
                        update deployments d set status='BUILD_SUCCEEDED',image_repository=a.image_repository,
                            image_tag=a.image_tag,image_digest=a.image_digest,completed_at=now(),updated_at=now()
                        from release_build_attempts a join deployments src on src.id=a.deployment_id
                        where a.job_id=? and a.status='BUILD_SUCCEEDED' and src.build_job_id=a.job_id
                          and d.release_group_id=? and d.service_key=? and d.status='PENDING'
                          and src.project_id=d.project_id and src.service_key=d.service_key
                          and src.created_by=d.created_by and src.repository_url=d.repository_url
                          and src.environment=d.environment and src.branch=d.branch
                        """,job.getValue(),g.id(),job.getKey());
                if (updated!=1) throw new IllegalStateException("Build origin changed during approval");
            }
        }
        Status status = reuse!=null && reuse.rebuild().isEmpty() ? Status.BUILD_SUCCEEDED : Status.APPROVED;
        transition(g, status, null);
        return status;
    }

    public GroupRolloutEvent rollout(UUID id) {
        return db.queryForList("select progress from release_rollout where release_group_id=?",String.class,id)
                .stream().map(value -> decode(value,GroupRolloutEvent.class)).findFirst().orElse(null);
    }

    public List<Control> controls(UUID id) {
        return db.query("""
                select request_id,operation,expected_revision,requested_at,coalesce(outcome,'QUEUED'),decision_revision
                from release_rollout_controls where release_group_id=? order by requested_at desc,request_id desc limit 30
                """,(rs,i) -> new Control(rs.getObject(1,UUID.class),rs.getString(2),rs.getLong(3),
                rs.getTimestamp(4).toInstant(),rs.getString(5),rs.getObject(6,Long.class)),id);
    }

    public UUID requestControl(GroupRolloutControl request, String subject) {
        int inserted = db.update("""
                insert into release_rollout_controls(request_id,release_group_id,command_id,operation,
                        expected_revision,requested_by,request)
                values (?,?,?,?,?,?,?::jsonb)
                on conflict (command_id,operation,expected_revision) do nothing
                """,request.requestId(),request.releaseGroupId(),request.commandId(),request.operation().name(),
                request.expectedRevision(),subject,encode(request));
        if (inserted==1) return request.requestId();
        return db.queryForObject("""
                select request_id from release_rollout_controls where command_id=? and operation=? and expected_revision=?
                """,UUID.class,request.commandId(),request.operation().name(),request.expectedRevision());
    }

    public void controlResult(GroupRolloutControl.Result result) {
        db.update("""
                update release_rollout_controls set outcome=?,decision_revision=?
                where request_id=? and request=?::jsonb and outcome is null
                """,result.outcome().name(),result.decisionRevision(),result.request().requestId(),encode(result.request()));
    }

    public boolean matchesCommand(UUID commandId, UUID id, long version, UUID project, String environment) {
        return !db.queryForList("""
                select 1 from release_transitions t join release_groups g on g.id=t.release_group_id
                  join deployments d on d.id=g.coordinator_id
                where t.command_id=? and t.release_group_id=? and t.manifest_version=?
                  and t.transition='REQUEST_INFRASTRUCTURE' and d.project_id=? and d.environment=?
                """,Integer.class,commandId,id,version,project,environment).isEmpty();
    }

    public boolean matchesReleasedImages(UUID id, Map<String, String> serviceImages) {
        if (serviceImages == null || serviceImages.isEmpty()) return false;
        var approval = db.queryForList("select approved_json from release_approvals where release_group_id=?", String.class, id)
                .stream().map(value -> decode(value, ApprovedRelease.class)).findFirst().orElse(null);
        if (approval == null) return false;
        var byKey = children(id).stream().collect(Collectors.toMap(Child::serviceKey, c -> c));
        if (approval.failurePolicy() == ApprovedRelease.FailurePolicy.ALL_OR_NOTHING
                && serviceImages.size() != byKey.size()) return false;
        for (var entry : serviceImages.entrySet()) {
            var child = byKey.get(entry.getKey());
            if (child == null || !"BUILD_SUCCEEDED".equals(child.status()) || !child.image().equals(entry.getValue()))
                return false;
        }
        return true;
    }

    public void recordRollout(GroupRolloutEvent progress, Instant occurredAt) {
        UUID id = progress.releaseGroupId();
        if (progress.revision() < 1 || progress.phase() == null || occurredAt==null
                || !matchesCommand(progress.commandId(),id,progress.manifestVersion(),
                        progress.projectId(),progress.environment())) return;
        var images = progress.services().entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().image()));
        if (!matchesReleasedImages(id, images)) return;
        db.update("""
                insert into release_rollout(command_id,release_group_id,revision,progress,occurred_at)
                values (?,?,?,?::jsonb,?) on conflict (command_id) do update
                set progress=excluded.progress,revision=excluded.revision,occurred_at=excluded.occurred_at
                where release_rollout.revision < excluded.revision
                """,progress.commandId(),id,progress.revision(),encode(progress),Timestamp.from(occurredAt));
    }

    public record ChildSource(UUID deploymentId, String serviceKey, String status, UUID sourceSnapshotId,
                              String repositoryUrl, String branch, String commitHash, String storagePath,
                              String checksum, long size) {}

    public List<ChildSource> childSources(UUID id) {
        return db.query("""
                select id,service_key,status,source_snapshot_id,repository_url,branch,commit_hash,
                       source_storage_path,archive_checksum,archive_size
                from deployments
                where release_group_id=? and service_key is not null order by service_key
                """, (r, i) -> new ChildSource(idAt(r, "id"), r.getString("service_key"), r.getString("status"),
                idAt(r, "source_snapshot_id"), r.getString("repository_url"), r.getString("branch"),
                r.getString("commit_hash"), r.getString("source_storage_path"), r.getString("archive_checksum"),
                r.getLong("archive_size")), id);
    }

    public List<Child> children(UUID id) {
        return db.query("""
                select d.id,d.service_key,d.status,d.build_job_id,d.image_repository,d.image_digest,d.error_code,
                       coalesce(a.attempt,0) as attempt
                from deployments d left join release_build_attempts a on a.job_id=d.build_job_id
                where d.release_group_id=? and d.service_key is not null order by d.service_key
                """, (r, i) -> new Child(idAt(r, "id"), r.getString("service_key"), r.getString("status"),
                idAt(r, "build_job_id"), r.getString("image_repository"), r.getString("image_digest"),
                r.getString("error_code"), r.getInt("attempt"), List.of()), id);
    }

    public record Attempt(UUID deployment, String key, UUID job, UUID stage) {}

    public List<Attempt> cancelChildren(UUID id) {
        var active = db.query("""
                select d.id,d.service_key,d.build_job_id,a.stage_execution_id
                from deployments d join release_build_attempts a on a.job_id=d.build_job_id and a.deployment_id=d.id
                where d.release_group_id=? and d.status='BUILDING' and d.service_key is not null
                """, (r, i) -> new Attempt(idAt(r, "id"), r.getString("service_key"),
                idAt(r, "build_job_id"), idAt(r, "stage_execution_id")), id);
        db.update("""
                update deployments set status=case when status='BUILDING' then 'CANCEL_REQUESTED' else 'CANCELLED' end,
                    updated_at=now() where release_group_id=? and service_key is not null and status in ('PENDING','BLOCKED','BUILDING')
                """, id);
        return active;
    }

    public boolean retry(ReleaseGroup g, String key) {
        return db.update("""
                update deployments set status='PENDING',build_job_id=null,error_code=null,error_message=null,
                    completed_at=null,updated_at=now() where release_group_id=? and service_key=?
                    and manifest_version=? and status='FAILED' and image_digest is null
                """, g.id(), key, g.manifestVersion()) == 1;
    }

    public List<UUID> timedOut(Instant now) {
        return db.queryForList("""
                select coordinator_id from release_groups where deadline_at<=? order by deadline_at
                limit 100 for update skip locked
                """, UUID.class, Timestamp.from(now));
    }
}
