package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.runtime.GroupRuntimeSample;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
@ConditionalOnProperty(name = "release.sandbox.enabled", havingValue = "true")
class SandboxSampling {
    private static final Logger LOG = LoggerFactory.getLogger(SandboxSampling.class);
    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final ObjectMapper json;
    private final DockerCli docker;
    private final DockerTelemetry telemetry;
    private final KafkaTemplate<String,Object> kafka;
    private final int seconds;
    private final AtomicBoolean reading = new AtomicBoolean();
    private final AtomicBoolean sending = new AtomicBoolean();

    SandboxSampling(JdbcTemplate db, TransactionTemplate transactions, ObjectMapper json, DockerCli docker,
                    DockerTelemetry telemetry, KafkaTemplate<String,Object> kafka,
                    @Value("${release.sandbox.sample-seconds:15}") int seconds) {
        this.db = db;
        this.transactions = transactions;
        this.json = json;
        this.docker = docker;
        this.telemetry = telemetry;
        this.kafka = kafka;
        this.seconds = seconds;
    }

    // Never block the scheduler that runs readiness checks and rollback.
    @Scheduled(fixedDelay = 1000)
    void poll() {
        if (seconds<=0) return;
        runOnce(reading,() -> {
            // Commit the FK check before any CLI calls, so it cannot block a rollout row lock.
            register();
            transactions.executeWithoutResult(status -> sample());
        });
        runOnce(sending,() -> transactions.executeWithoutResult(status -> publish()));
    }

    private void runOnce(AtomicBoolean busy, Runnable task) {
        if (!busy.compareAndSet(false,true)) return;
        Thread.startVirtualThread(() -> {
            try {
                task.run();
            } catch (RuntimeException failed) {
                LOG.warn("Runtime sampling unavailable, will retry");
            } finally {
                busy.set(false);
            }
        });
    }

    private record Job(UUID commandId, String payload, boolean alternate, Instant from, Instant until) {}

    void register() {
        db.update("""
                insert into sandbox_sampling(command_id,sampled_until)
                select c.command_id,c.created_at from sandbox_commands c where c.status='PREPARED'
                  and c.rollout_revision>0 and not exists (
                      select 1 from sandbox_sampling s where s.command_id=c.command_id
                  ) on conflict do nothing
                """);
    }

    void sample() {
        if (!Boolean.TRUE.equals(db.queryForObject("""
                select exists(select from sandbox_sampling s join sandbox_commands c using(command_id)
                where c.status='PREPARED' and s.due_at<=now() and s.pending is null)
                """,Boolean.class))) return;
        String engine = docker.run("info","--format","{{.ID}}");
        var jobs = db.query("""
                select s.command_id,c.payload,c.alternate,s.sampled_until,now()
                from sandbox_sampling s join sandbox_commands c using(command_id)
                where c.engine_id=? and c.status='PREPARED' and s.due_at<=now() and s.pending is null
                and s.sampled_until<now() order by s.due_at limit 1 for update of s skip locked
                """,(rs,i) -> new Job(rs.getObject(1,UUID.class),rs.getString(2),rs.getBoolean(3),
                rs.getTimestamp(4).toInstant(),rs.getTimestamp(5).toInstant()),engine);
        if (jobs.isEmpty()) return;
        var job = jobs.getFirst();
        try {
            var cmd = json.readValue(job.payload,GroupInfrastructureRequestedEvent.class);
            var sample = telemetry.collect(cmd,job.alternate,job.from,job.until);
            var event = DomainEvent.of("GroupRuntimeSample",cmd.releaseGroupId(),cmd.releaseGroupId(),sample);
            db.update("""
                    update sandbox_sampling set sampled_until=?,due_at=now()+?*interval '1 second',pending=?::jsonb
                    where command_id=?
                    """,Timestamp.from(job.until),seconds,json.writeValueAsString(event),job.commandId);
        } catch (JsonProcessingException | SandboxUnavailable invalid) {
            db.update("update sandbox_sampling set due_at=now()+interval '10 seconds' where command_id=?",job.commandId);
            LOG.warn("Could not sample command {}",job.commandId);
        }
    }

    void publish() {
        var pending = db.queryForList("""
                select pending from sandbox_sampling where pending is not null
                order by sampled_until limit 1 for update skip locked
                """,String.class);
        if (pending.isEmpty()) return;
        try {
            var type = json.getTypeFactory().constructParametricType(DomainEvent.class,GroupRuntimeSample.class);
            DomainEvent<GroupRuntimeSample> event = json.readValue(pending.getFirst(),type);
            kafka.send(KafkaTopics.GROUP_RUNTIME_SAMPLES,event.aggregateId().toString(),event).get(10,TimeUnit.SECONDS);
            db.update("update sandbox_sampling set pending=null where command_id=?",event.payload().commandId());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new SandboxUnavailable();
        } catch (Exception failed) {
            throw new SandboxUnavailable();
        }
    }
}
