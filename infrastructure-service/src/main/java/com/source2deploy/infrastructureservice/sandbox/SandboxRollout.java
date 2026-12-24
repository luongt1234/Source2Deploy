package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.GroupRolloutEvent;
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
    @KafkaListener(topics = KafkaTopics.GROUP_ROLLOUT_EVENTS, groupId = "infrastructure-rollout")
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
                || action.phase() != STARTING && action.phase() != ROLLING_BACK) return;
        var pending = db.queryForList("""
                select payload from sandbox_commands where command_id=? and release_group_id=? and project_id=?
                  and environment=? and status='PREPARED' and rollout_revision < ?
                  and (rollout_revision+1=? or ?) for update
                """,String.class,action.commandId(),action.releaseGroupId(),action.projectId(),action.environment(),
                action.revision(),action.revision(),action.phase()==ROLLING_BACK);
        if (pending.isEmpty()) return;
        var cmd = json.readValue(pending.getFirst(), GroupInfrastructureRequestedEvent.class);
        if (cmd.manifestVersion()!=action.manifestVersion() || !cmd.images().keySet().equals(action.services().keySet())
                || cmd.workloads().isEmpty() || cmd.workloads().values().stream().anyMatch(w -> w.requires()==null)
                || !cmd.images().keySet().containsAll(action.startOrder())
                || action.startKey()!=null && (action.startOrder().isEmpty()
                    || !action.startKey().equals(action.startOrder().getLast()))
                || cmd.images().entrySet().stream().anyMatch(e ->
                        !e.getValue().equals(action.services().get(e.getKey()).image()))) return;
        db.update("""
                update sandbox_commands set rollout_revision=?, rollout_action=?::jsonb,next_attempt=null,
                rollout_due=now()+? * interval '1 second',runtime_result=null,runtime_published_at=null where command_id=?
                """,action.revision(),json.writeValueAsString(action),
                action.phase()==STARTING && action.startKey()==null ? 1 : 0,cmd.commandId());
    }

    @Scheduled(fixedDelay = 250)
    @Transactional
    public void execute() throws JsonProcessingException {
        if (!Boolean.TRUE.equals(db.queryForObject("""
                select exists(select from sandbox_commands where status='PREPARED' and rollout_due<=now())
                """,Boolean.class))) return;
        var engine = docker.run("info","--format","{{.ID}}");
        var rows = db.queryForList("""
                select payload::text,rollout_action::text from sandbox_commands where engine_id=?
                and rollout_due<=now() and status='PREPARED' order by rollout_due limit 1 for update skip locked
                """,engine);
        if (rows.isEmpty()) return;
        var row = rows.getFirst();
        var cmd = json.readValue((String)row.get("payload"),GroupInfrastructureRequestedEvent.class);
        var action = json.readValue((String)row.get("rollout_action"),GroupRolloutEvent.class);
        Map<String,State> states = new TreeMap<>();
        var outcome = OBSERVED;
        try {
            if (action.phase()==ROLLING_BACK) {
                runtime.retire(cmd,action.startOrder());
                worker.protectRollback(cmd);
                outcome = REMOVED;
            } else {
                var grants = policy.authorize(cmd);
                if (action.startKey()!=null) {
                    var deadline = action.services().get(action.startKey()).deadline();
                    if (deadline==null || !java.time.Instant.now().isBefore(deadline)) throw new SandboxUnavailable();
                }
                for (var key : cmd.workloads().keySet()) {
                    states.put(key,inspect(cmd,key,grants.get(key),key.equals(action.startKey())));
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
                """, outcome==REMOVED ? "RETIRED" : "PREPARED",json.writeValueAsString(event),cmd.commandId());
    }

    private State inspect(GroupInfrastructureRequestedEvent cmd, String key, SandboxPolicy.Grant grant, boolean start) {
        String scope = DockerSandbox.scope(cmd);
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
                yield inspect(cmd,key,grant,false);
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
