package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.GroupInfrastructureResultEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.concurrent.TimeUnit;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "release.sandbox.enabled", havingValue = "true")
public class SandboxWorker {
    private static final Logger LOG = LoggerFactory.getLogger(SandboxWorker.class);
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final SandboxPolicy policy;
    private final SandboxRuntime runtime;
    private final SandboxDatabases databases;
    private final SandboxImages images;
    private final SandboxCluster cluster;
    private final KafkaTemplate<String, Object> kafka;

    SandboxWorker(JdbcTemplate db, ObjectMapper json, SandboxPolicy policy, SandboxRuntime runtime,
                  KafkaTemplate<String, Object> kafka, SandboxDatabases databases, SandboxImages images, SandboxCluster cluster) {
        this.cluster = cluster;
        this.images = images;
        this.databases = databases;
        this.db = db;
        this.json = json;
        this.policy = policy;
        this.runtime = runtime;
        this.kafka = kafka;
    }

    @Transactional
    @KafkaListener(topics = KafkaTopics.GROUP_INFRASTRUCTURE_EVENTS, groupId = "infrastructure-sandbox")
    public void receive(DomainEvent<?> event) {
        if (event == null || event.version() != 1 || !"GroupInfrastructureRequestedEvent".equals(event.eventType())
                || event.payload() == null) return;
        GroupInfrastructureRequestedEvent cmd;
        try {
            cmd = json.convertValue(event.payload(), GroupInfrastructureRequestedEvent.class);
        } catch (IllegalArgumentException invalid) {
            LOG.warn("Invalid infrastructure payload for {}", event.eventId());
            return;
        }
        if (!cmd.commandId().equals(event.eventId()) || !cmd.releaseGroupId().equals(event.correlationId())
                || !cmd.environment().matches("[A-Za-z0-9._-]{1,50}")) return;

        // Reserve the environment before Docker I/O. The unique index also fences partial attempts after a crash.
        String payload = encode(cmd);
        // A candidate must share the stable Engine, but never its workload network.
        var live = db.queryForList("""
                select command_id,engine_id,alternate from sandbox_commands
                where project_id=? and environment=? and stable and status='PREPARED' for update
                """,cmd.projectId(),cmd.environment());
        var previous = live.isEmpty() ? Map.<String,Object>of() : live.getFirst();
        int inserted = db.update("""
                insert into sandbox_commands(command_id,release_group_id,project_id,environment,payload,status,
                                             previous_command_id,engine_id,alternate)
                values (?,?,?,?,?::jsonb,'PENDING',?,?,?) on conflict do nothing
                """, cmd.commandId(), cmd.releaseGroupId(), cmd.projectId(), cmd.environment(), payload,
                previous.get("command_id"),previous.get("engine_id"),Boolean.FALSE.equals(previous.get("alternate")));
        if (inserted == 1) return;
        if (db.update("""
                update sandbox_commands set next_attempt=now()
                where command_id=? and payload=?::jsonb and status in ('PENDING','PREPARED') and rollout_revision=0
                """, cmd.commandId(), payload) == 1) return;
        // A conflicting command/group ID must never replace a stored command, even after retirement.
        db.update("""
                insert into sandbox_commands(command_id,release_group_id,project_id,environment,payload,status,next_attempt,result)
                values (?,?,?,?,?::jsonb,'REJECTED',null,?::jsonb) on conflict do nothing
                """, cmd.commandId(), cmd.releaseGroupId(), cmd.projectId(), cmd.environment(), payload,
                encode(DomainEvent.of("GroupInfrastructureResultEvent", cmd.releaseGroupId(), cmd.releaseGroupId(),
                        rejection(cmd, "ENVIRONMENT_BUSY"))));
    }

    @Scheduled(fixedDelay = 1000)
    @Transactional
    public void reconcile() throws JsonProcessingException {
        var claim = cluster.claim();
        if (claim == null) return;
        var cmd = json.readValue(claim.payload(), GroupInfrastructureRequestedEvent.class);
        var network = DockerSandbox.network(cmd,claim.alternate());
        try {
            if ("RETIRING".equals(claim.status())) {
                if (claim.action()==null && !claim.alternate()) runtime.retire(cmd);
                else {
                    var order = claim.action()==null ? java.util.List.<String>of() :
                            json.readValue(claim.action(),com.source2deploy.event.manifest.GroupRolloutEvent.class).startOrder();
                    runtime.retire(cmd,order,network);
                }
                protectRollback(cmd);
                db.update("update sandbox_commands set status='RETIRED',stable=false,next_attempt=null where command_id=?", cmd.commandId());
                return;
            }
            GroupInfrastructureResultEvent result;
            try {
                var grants = policy.authorize(cmd);
                var previous = claim.previous()==null ? null :
                        json.readValue(claim.previous(),GroupInfrastructureRequestedEvent.class);
                if (previous!=null) SandboxIngress.checkUpgrade(previous,cmd);
                if (!cluster.reserve(claim,cmd,grants)) return;
                images.verify(cmd);
                runtime.preflight(cmd, grants);
                databases.prepare(cmd, grants);
                if ("PENDING".equals(claim.status())) {
                    db.update("update sandbox_commands set status='STAGING',next_attempt=now() where command_id=?",
                            cmd.commandId());
                    return;
                }
                result = previous==null ? runtime.prepare(cmd,grants) : runtime.prepareUpgrade(cmd,grants,network,
                        new GroupInfrastructureResultEvent.Stable(previous.commandId(),previous.releaseGroupId(),
                                previous.images()),claim.port());
            } catch (SandboxPolicy.Denied denied) {
                result = rejection(cmd, denied.getMessage());
            }
            if (result.errorCode() != null && !"PENDING".equals(claim.status())) {
                // Remove only objects labelled for this command, including any left by a previous partial attempt.
                if (claim.alternate()) runtime.retire(cmd,java.util.List.of(),network);
                else runtime.retire(cmd);
            }
            if (result.errorCode() != null) protectRollback(cmd);
            var envelope = DomainEvent.of("GroupInfrastructureResultEvent", cmd.releaseGroupId(), cmd.releaseGroupId(), result);
            db.update("""
                    update sandbox_commands set status=?,next_attempt=null,result=?::jsonb,published_at=null
                    where command_id=? and (result is null or result->'payload' <> ?::jsonb)
                    """, result.errorCode() == null ? "PREPARED" : "REJECTED", encode(envelope), cmd.commandId(), encode(result));
            db.update("update sandbox_commands set next_attempt=null where command_id=?", cmd.commandId());
        } catch (SandboxUnavailable unavailable) {
            LOG.warn("Sandbox unavailable for {}, retrying in 30 seconds", cmd.commandId());
            db.update("update sandbox_commands set next_attempt=now()+interval '30 seconds' where command_id=?", cmd.commandId());
        }
    }

    @Scheduled(fixedDelay = 1000)
    @Transactional
    public void publish() throws Exception {
        var pending = db.queryForList("""
                select result from sandbox_commands where result is not null and published_at is null
                order by created_at limit 1 for update skip locked
                """, String.class);
        if (pending.isEmpty()) return;
        var type = json.getTypeFactory().constructParametricType(DomainEvent.class, GroupInfrastructureResultEvent.class);
        DomainEvent<GroupInfrastructureResultEvent> event = json.readValue(pending.getFirst(), type);
        kafka.send(KafkaTopics.GROUP_INFRASTRUCTURE_RESULTS, event.correlationId().toString(), event)
                .get(10, TimeUnit.SECONDS);
        db.update("update sandbox_commands set published_at=now() where command_id=?", event.payload().commandId());
    }

    void protectRollback(GroupInfrastructureRequestedEvent cmd) {
        db.update("""
                update sandbox_image_holds set protected_until=now()+interval '7 days'
                where command_id=? and protected_until='infinity'
                """, cmd.commandId());
    }

    private GroupInfrastructureResultEvent rejection(GroupInfrastructureRequestedEvent cmd, String code) {
        return new GroupInfrastructureResultEvent(cmd.commandId(), cmd.releaseGroupId(), cmd.manifestVersion(),
                cmd.projectId(), cmd.environment(), null, null, Map.of(), code);
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Cannot serialize sandbox command");
        }
    }
}
