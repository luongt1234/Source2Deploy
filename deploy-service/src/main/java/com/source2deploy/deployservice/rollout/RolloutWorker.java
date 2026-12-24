package com.source2deploy.deployservice.rollout;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.manifest.GroupInfrastructureResultEvent;
import com.source2deploy.event.manifest.GroupRolloutEvent;
import com.source2deploy.event.manifest.GroupRuntimeResult;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import static com.source2deploy.event.manifest.GroupRolloutEvent.Phase.*;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "release.rollout.worker-enabled", havingValue = "true")
public class RolloutWorker {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final KafkaTemplate<String,Object> kafka;

    RolloutWorker(JdbcTemplate db, ObjectMapper json, KafkaTemplate<String,Object> kafka) {
        this.db = db;
        this.json = json;
        this.kafka = kafka;
    }

    private <T> T payload(DomainEvent<?> event, Class<T> type) {
        if (event == null || event.version() != 1 || !type.getSimpleName().equals(event.eventType())
                || event.aggregateId() == null || !event.aggregateId().equals(event.correlationId())) return null;
        try {
            return json.convertValue(event.payload(),type);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }

    @Transactional
    @KafkaListener(topics = KafkaTopics.GROUP_INFRASTRUCTURE_RESULTS, groupId = "deploy-rollout-prepared")
    public void prepared(DomainEvent<?> event) {
        var plan = payload(event,GroupInfrastructureResultEvent.class);
        if (plan == null || plan.errorCode() != null || plan.commandId() == null || plan.manifestVersion() < 1
                || !event.aggregateId().equals(plan.releaseGroupId()) || plan.targets().isEmpty()
                || !plan.containers().keySet().equals(plan.targets().keySet())) return;
        var decision = new Rollout(plan,null).begin(Instant.now());
        db.update("""
                insert into rollout_groups(command_id,release_group_id,project_id,environment,plan,decision,phase,expires_at)
                select ?,?,project_id,environment,?::jsonb,?::jsonb,?,? from rollout_projects
                where project_id=? and environment=? and enabled on conflict do nothing
                """,plan.commandId(),plan.releaseGroupId(),encode(plan),envelope(decision),decision.phase().name(),
                expires(decision),plan.projectId(),plan.environment());
    }

    @Transactional
    @KafkaListener(topics = KafkaTopics.GROUP_RUNTIME_RESULTS, groupId = "deploy-rollout-observations")
    public void observed(DomainEvent<?> event) {
        var result = payload(event,GroupRuntimeResult.class);
        if (result == null || !event.aggregateId().equals(result.releaseGroupId())) return;
        var pending = db.query("""
                select plan,decision from rollout_groups where command_id=? and release_group_id=?
                and phase in ('STARTING','ROLLING_BACK') for update
                """, (rs,i) -> read(rs.getString(1),rs.getString(2)),result.commandId(),result.releaseGroupId());
        if (pending.isEmpty()) return;
        var current = pending.getFirst();
        if (current.last.revision() != result.revision()) return;
        save(current.rollout.observe(current.last,result,Instant.now()));
    }

    private record Pending(Rollout rollout, GroupRolloutEvent last) {}

    private Pending read(String plan, String decision) {
        try {
            var last = json.treeToValue(json.readTree(decision).required("payload"),GroupRolloutEvent.class);
            return new Pending(new Rollout(json.readValue(plan,GroupInfrastructureResultEvent.class),last),last);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Unreadable rollout");
        }
    }

    @Scheduled(fixedDelay = 1000)
    @Transactional
    public void expire() {
        var expired = db.query("""
                select plan,decision from rollout_groups where expires_at<=now()
                order by expires_at limit 1 for update skip locked
                """, (rs,i) -> read(rs.getString(1),rs.getString(2)));
        for (var current : expired) {
            var last = current.last;
            if (last.phase() == STARTING) save(current.rollout.rollback(GroupRolloutEvent.Failure.TIMEOUT));
            else save(current.rollout.observe(last,new GroupRuntimeResult(last.commandId(),last.releaseGroupId(),
                    last.revision(),GroupRuntimeResult.Outcome.ERROR,java.util.Map.of()),Instant.now()));
        }
    }

    private Timestamp expires(GroupRolloutEvent decision) {
        if (decision.phase() == ROLLING_BACK) return Timestamp.from(Instant.now().plusSeconds(180));
        if (decision.phase() != STARTING) return null;
        return Timestamp.from(decision.services().values().stream().map(GroupRolloutEvent.Service::deadline)
                .filter(java.util.Objects::nonNull).min(Instant::compareTo).orElseThrow());
    }

    private void save(GroupRolloutEvent decision) {
        db.update("""
                update rollout_groups set decision=?::jsonb,phase=?,expires_at=?,published_at=null,updated_at=now()
                where command_id=?
                """,envelope(decision),decision.phase().name(),expires(decision),decision.commandId());
    }

    private String envelope(GroupRolloutEvent decision) {
        return encode(DomainEvent.of("GroupRolloutEvent",decision.releaseGroupId(),decision.releaseGroupId(),decision));
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Cannot serialize rollout");
        }
    }

    @Scheduled(fixedDelay = 250)
    @Transactional
    public void publish() throws Exception {
        var pending = db.queryForList("""
                select decision from rollout_groups where published_at is null order by updated_at
                limit 1 for update skip locked
                """,String.class);
        if (pending.isEmpty()) return;
        var type = json.getTypeFactory().constructParametricType(DomainEvent.class,GroupRolloutEvent.class);
        DomainEvent<GroupRolloutEvent> event = json.readValue(pending.getFirst(),type);
        kafka.send(KafkaTopics.GROUP_ROLLOUT_EVENTS,event.aggregateId().toString(),event).get(10, TimeUnit.SECONDS);
        db.update("update rollout_groups set published_at=now() where command_id=?",event.payload().commandId());
    }
}
