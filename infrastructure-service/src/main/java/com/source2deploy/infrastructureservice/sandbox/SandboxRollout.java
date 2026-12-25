package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.GroupRolloutEvent;
import com.source2deploy.event.manifest.GroupInfrastructureResultEvent.Stable;
import com.source2deploy.event.manifest.GroupRuntimeResult;
import com.source2deploy.event.manifest.GroupRuntimeResult.State;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;

import static com.source2deploy.event.manifest.GroupRolloutEvent.Phase.*;
import static com.source2deploy.event.manifest.GroupRuntimeResult.Outcome.*;

@Component
@ConditionalOnProperty(name = "release.sandbox.enabled", havingValue = "true")
public class SandboxRollout {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final DockerCli docker;
    private final DockerSandbox runtime;
    private final SandboxPolicy policy;
    private final SandboxWorker worker;
    private final KafkaTemplate<String,Object> kafka;

    SandboxRollout(JdbcTemplate db, ObjectMapper json, DockerCli docker, DockerSandbox runtime,
                   SandboxPolicy policy, SandboxWorker worker, KafkaTemplate<String,Object> kafka) {
        this.db = db;
        this.json = json;
        this.docker = docker;
        this.runtime = runtime;
        this.policy = policy;
        this.worker = worker;
        this.kafka = kafka;
    }

    @Transactional
    @KafkaListener(topics = KafkaTopics.GROUP_ROLLOUT_EVENTS, groupId = "infrastructure-rollout-slots")
    public void receive(DomainEvent<?> event) throws JsonProcessingException {
        if (event == null || event.version()!=1 || !"GroupRolloutEvent".equals(event.eventType())) return;
        GroupRolloutEvent action;
        try {
            action = json.convertValue(event.payload(),GroupRolloutEvent.class);
        } catch (IllegalArgumentException invalid) {
            return;
        }
        if (action == null || action.releaseGroupId() == null || !action.releaseGroupId().equals(event.aggregateId())
                || !action.releaseGroupId().equals(event.correlationId())
                || action.phase()!=STARTING && action.phase()!=ROLLING_BACK
                && action.phase()!=SWITCHING && action.phase()!=HEALTHY) return;
        var pending = db.queryForList("""
                select payload from sandbox_commands where command_id=? and release_group_id=? and project_id=?
                  and environment=? and status='PREPARED' and not stable and rollout_revision < ?
                  and (rollout_revision+1=? or ?) for update
                """,String.class,action.commandId(),action.releaseGroupId(),action.projectId(),action.environment(),
                action.revision(),action.revision(),action.phase()==ROLLING_BACK);
        if (pending.isEmpty()) {
            if (action.phase()==ROLLING_BACK) replayRetirement(action);
            return;
        }
        var cmd = json.readValue(pending.getFirst(), GroupInfrastructureRequestedEvent.class);
        if (cmd.manifestVersion()!=action.manifestVersion() || !cmd.images().keySet().equals(action.services().keySet())
                || cmd.workloads().isEmpty() || cmd.workloads().values().stream().anyMatch(w -> w.requires()==null)
                || !cmd.images().keySet().containsAll(action.startOrder())
                || action.startKey()!=null && (action.startOrder().isEmpty()
                    || !action.startKey().equals(action.startOrder().getLast()))
                || cmd.images().entrySet().stream().anyMatch(e ->
                        !e.getValue().equals(action.services().get(e.getKey()).image()))) return;
        var before = previous(cmd);
        if (!java.util.Objects.equals(action.previous(),before==null ? null :
                new Stable(before.commandId(),before.releaseGroupId(),before.images()))) return;
        if (action.phase()==HEALTHY) {
            promote(cmd,before,action);
            return;
        }
        if (action.phase()==SWITCHING && (before==null || event.occurredAt()==null)) return;
        var deadline = action.phase()==SWITCHING
                ? java.sql.Timestamp.from(event.occurredAt().plusSeconds(GroupRolloutEvent.SWITCH_SECONDS)) : null;
        db.update("""
                update sandbox_commands set rollout_revision=?, rollout_action=?::jsonb,next_attempt=null,switch_deadline=?,
                rollout_due=now()+? * interval '1 second',runtime_result=null,runtime_published_at=null where command_id=?
                """,action.revision(),json.writeValueAsString(action),deadline,
                action.phase()==STARTING && action.startKey()==null ? 1 : 0,cmd.commandId());
    }

    // Cleanup may have committed before the coordinator timed out waiting for the result.
    // Only re-acknowledge an identical, verified rollback. A newer release may already own these names.
    private void replayRetirement(GroupRolloutEvent action) throws JsonProcessingException {
        var rows = db.queryForList("""
                select rollout_action from sandbox_commands
                where command_id=? and release_group_id=? and project_id=? and environment=?
                  and status='RETIRED' and not stable and rollout_revision<?
                  and rollout_action->>'phase'='ROLLING_BACK'
                  and runtime_result#>>'{payload,outcome}'=?
                  and (runtime_result#>>'{payload,revision}')::bigint=rollout_revision
                for update
                """,String.class,action.commandId(),action.releaseGroupId(),action.projectId(),action.environment(),
                action.revision(),action.previous()==null ? "REMOVED" : "RESTORED");
        if (rows.isEmpty()) return;
        var old = json.readValue(rows.getFirst(),GroupRolloutEvent.class);
        var expected = new GroupRolloutEvent(old.commandId(),old.releaseGroupId(),old.projectId(),old.environment(),
                old.manifestVersion(),action.revision(),old.phase(),old.startOrder(),old.startKey(),old.services(),
                old.errorCode(),old.previous());
        if (!expected.equals(action)) return;
        var result = new GroupRuntimeResult(action.commandId(),action.releaseGroupId(),action.revision(),
                action.previous()==null ? REMOVED : RESTORED,Map.of());
        var event = DomainEvent.of("GroupRuntimeResult",action.releaseGroupId(),action.releaseGroupId(),result);
        db.update("""
                update sandbox_commands set rollout_revision=?,rollout_action=?::jsonb,runtime_result=?::jsonb,
                runtime_published_at=null where command_id=?
                """,action.revision(),json.writeValueAsString(action),json.writeValueAsString(event),action.commandId());
    }

    private GroupInfrastructureRequestedEvent previous(GroupInfrastructureRequestedEvent cmd)
            throws JsonProcessingException {
        var rows = db.queryForList("""
                select p.payload from sandbox_commands c left join sandbox_commands p
                  on p.command_id=c.previous_command_id and p.project_id=c.project_id and p.environment=c.environment
                  and p.engine_id=c.engine_id and p.alternate<>c.alternate and p.stable and p.status='PREPARED'
                where c.command_id=? and c.previous_command_id is not null
                """,String.class,cmd.commandId());
        if (rows.isEmpty()) return null;
        if (rows.getFirst()==null) throw new SandboxUnavailable();
        return json.readValue(rows.getFirst(),GroupInfrastructureRequestedEvent.class);
    }

    private void promote(GroupInfrastructureRequestedEvent cmd, GroupInfrastructureRequestedEvent before,
                         GroupRolloutEvent action) {
        // Preserve the old workload until deploy-service commits HEALTHY. A lost switch ACK can still roll back.
        if (db.queryForList("""
                select 1 from sandbox_commands where command_id=? and rollout_due is null
                and runtime_result#>>'{payload,outcome}'=? and (runtime_result#>>'{payload,revision}')::bigint=?
                """,Integer.class,cmd.commandId(),before==null ? "OBSERVED" : "SWITCHED",
                action.revision()-1).isEmpty()) return;
        if (before!=null && db.update("""
                update sandbox_commands set status='RETIRING',next_attempt=now()
                where command_id=? and stable and status='PREPARED'
                """,before.commandId())!=1) throw new SandboxUnavailable();
        db.update("""
                update sandbox_commands set stable=true,rollout_revision=?,next_attempt=null where command_id=?
                """,action.revision(),cmd.commandId());
    }

    @Scheduled(fixedDelay = 250)
    @Transactional
    public void execute() throws JsonProcessingException {
        if (!Boolean.TRUE.equals(db.queryForObject("""
                select exists(select from sandbox_commands where status='PREPARED' and rollout_due<=now())
                """,Boolean.class))) return;
        var engine = docker.run("info","--format","{{.ID}}");
        var rows = db.queryForList("""
                select payload::text,rollout_action::text,alternate,switch_deadline>now() as within_deadline,
                       (result#>>'{payload,loopbackPort}')::integer as port
                from sandbox_commands where engine_id=?
                and rollout_due<=now() and status='PREPARED' order by rollout_due limit 1 for update skip locked
                """,engine);
        if (rows.isEmpty()) return;
        var row = rows.getFirst();
        var cmd = json.readValue((String)row.get("payload"),GroupInfrastructureRequestedEvent.class);
        var action = json.readValue((String)row.get("rollout_action"),GroupRolloutEvent.class);
        boolean alternate = (boolean)row.get("alternate");
        String network = DockerSandbox.network(cmd,alternate);
        Integer port = (Integer)row.get("port");
        Map<String,State> states = new TreeMap<>();
        var outcome = OBSERVED;
        try {
            var before = previous(cmd);
            if (action.phase()==ROLLING_BACK) {
                if (before!=null) {
                    routeAndVerify(before,!alternate,port);
                    runtime.retire(cmd,action.startOrder(),network);
                } else {
                    runtime.retire(cmd,action.startOrder());
                }
                worker.protectRollback(cmd);
                outcome = before==null ? REMOVED : RESTORED;
            } else if (action.phase()==SWITCHING) {
                if (before==null || !Boolean.TRUE.equals(row.get("within_deadline"))) throw new SandboxUnavailable();
                routeAndVerify(cmd,alternate,port);
                outcome = SWITCHED;
            } else {
                var grants = policy.authorize(cmd);
                if (action.startKey()!=null) {
                    var deadline = action.services().get(action.startKey()).deadline();
                    if (deadline==null || !java.time.Instant.now().isBefore(deadline)) throw new SandboxUnavailable();
                }
                for (var key : cmd.workloads().keySet()) {
                    states.put(key,inspect(cmd,key,grants.get(key),key.equals(action.startKey()),network));
                }
            }
        } catch (SandboxUnavailable | SandboxPolicy.Denied failed) {
            outcome = ERROR;
            states.clear();
        }
        var result = new GroupRuntimeResult(cmd.commandId(),cmd.releaseGroupId(),action.revision(),outcome,states);
        var event = DomainEvent.of("GroupRuntimeResult",cmd.releaseGroupId(),cmd.releaseGroupId(),result);
        db.update("""
                update sandbox_commands set status=?,rollout_due=null,runtime_result=?::jsonb
                where command_id=?
                """, outcome==REMOVED || outcome==RESTORED ? "RETIRED" : "PREPARED",json.writeValueAsString(event),cmd.commandId());
    }

    private void routeAndVerify(GroupInfrastructureRequestedEvent release, boolean alternate, Integer port) {
        var grants = policy.authorize(release);
        var network = DockerSandbox.network(release,alternate);
        verifyReady(release,grants,network);
        new SandboxSwitch(docker).route(release,alternate,port);
        verifyReady(release,grants,network);
    }

    private void verifyReady(GroupInfrastructureRequestedEvent release, Map<String,SandboxPolicy.Grant> grants,
                             String network) {
        var jobs = new java.util.HashSet<String>();
        release.workloads().values().forEach(w -> w.requires().forEach((key,condition) -> {
            if (condition==GroupInfrastructureRequestedEvent.Condition.COMPLETED) jobs.add(key);
        }));
        for (var entry : release.workloads().entrySet()) {
            var key = entry.getKey();
            var state = inspect(release,key,grants.get(key),false,network);
            if (jobs.contains(key) ? state!=State.EXITED_ZERO :
                    state!=State.HEALTHY && !(state==State.RUNNING && entry.getValue().readiness()==null))
                throw new SandboxUnavailable();
        }
    }

    private State inspect(GroupInfrastructureRequestedEvent cmd, String key, SandboxPolicy.Grant grant,
                          boolean start, String scope) {
        var container = docker.inspect("container",scope + "-" + key);
        runtime.checkContainer(container,scope,grant,false);
        if (!cmd.commandId().toString().equals(container.at("/Config/Labels/s2d.command").asText())
                || !cmd.images().get(key).equals(container.at("/Config/Image").asText()))
            throw new SandboxUnavailable();
        var state = container.path("State");
        return switch (state.path("Status").asText()) {
            case "created" -> {
                if (!start) yield State.CREATED;
                // A replay after a crash sees running/exited and never restarts a one-shot.
                docker.run("start",container.required("Id").asText());
                yield inspect(cmd,key,grant,false,scope);
            }
            case "running" -> switch (state.at("/Health/Status").asText()) {
                case "healthy" -> State.HEALTHY;
                case "starting" -> State.CHECKING;
                case "unhealthy" -> State.UNHEALTHY;
                default -> State.RUNNING;
            };
            case "exited" -> state.path("ExitCode").asInt(-1)==0 ? State.EXITED_ZERO : State.FAILED;
            default -> State.FAILED;
        };
    }

    @Scheduled(fixedDelay = 250)
    @Transactional
    public void publish() throws Exception {
        var pending = db.queryForList("""
                select runtime_result from sandbox_commands where runtime_result is not null
                and runtime_published_at is null order by created_at limit 1 for update skip locked
                """, String.class);
        if (pending.isEmpty()) return;
        var type = json.getTypeFactory().constructParametricType(DomainEvent.class,GroupRuntimeResult.class);
        DomainEvent<GroupRuntimeResult> event = json.readValue(pending.getFirst(),type);
        kafka.send(KafkaTopics.GROUP_RUNTIME_RESULTS,event.aggregateId().toString(),event).get(10,TimeUnit.SECONDS);
        db.update("update sandbox_commands set runtime_published_at=now() where command_id=?",event.payload().commandId());
    }
}
