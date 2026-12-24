package com.source2deploy.deployservice.rollout;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.manifest.GroupInfrastructureResultEvent;
import com.source2deploy.event.manifest.GroupRolloutEvent;
import com.source2deploy.event.manifest.GroupRolloutControl;
import com.source2deploy.event.manifest.GroupRolloutControl.Outcome;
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
        // Serialize admission and promotion on the project row, including the first release.
        if (db.queryForList("""
                select 1 from rollout_projects where project_id=? and environment=? and enabled for update
                """,Integer.class,plan.projectId(),plan.environment()).isEmpty()) return;
        var active = db.queryForList("""
                select plan from rollout_groups where project_id=? and environment=? and stable
                """,String.class,plan.projectId(),plan.environment());
        if (active.isEmpty() != (plan.previous()==null)) return;
        if (!active.isEmpty()) {
            try {
                var old = json.readValue(active.getFirst(),GroupInfrastructureResultEvent.class);
                var images = new java.util.TreeMap<String,String>();
                old.targets().forEach((key,t) -> images.put(key,t.image()));
                if (!new GroupInfrastructureResultEvent.Stable(old.commandId(),old.releaseGroupId(),images)
                        .equals(plan.previous())) return;
            } catch (JsonProcessingException invalid) {
                throw new IllegalStateException("Unreadable stable release");
            }
        }
        var decision = new Rollout(plan,null).begin(Instant.now());
        db.update("""
                insert into rollout_groups(command_id,release_group_id,project_id,environment,plan,decision,phase,expires_at,previous_command_id)
                values (?,?,?,?,?::jsonb,?::jsonb,?,?,?) on conflict do nothing
                """,plan.commandId(),plan.releaseGroupId(),plan.projectId(),plan.environment(),encode(plan),
                envelope(decision),decision.phase().name(),expires(decision),
                plan.previous()==null ? null : plan.previous().commandId());
    }

    @Transactional
    @KafkaListener(topics = KafkaTopics.GROUP_RUNTIME_RESULTS, groupId = "deploy-rollout-observations")
    public void observed(DomainEvent<?> event) {
        var result = payload(event,GroupRuntimeResult.class);
        if (result == null || !event.aggregateId().equals(result.releaseGroupId())) return;
        var pending = db.query("""
                select plan,decision from rollout_groups where command_id=? and release_group_id=?
                and phase in ('STARTING','SWITCHING','ROLLING_BACK') and expires_at>now() for update
                """, (rs,i) -> read(rs.getString(1),rs.getString(2)),result.commandId(),result.releaseGroupId());
        if (pending.isEmpty()) return;
        var current = pending.getFirst();
        if (current.last.revision() != result.revision()) return;
        save(current.rollout.observe(current.last,result,Instant.now()));
    }

    @Transactional
    @KafkaListener(topics = KafkaTopics.GROUP_ROLLOUT_CONTROLS, groupId = "deploy-rollout-controls")
    public void control(DomainEvent<?> event) {
        var request = payload(event,GroupRolloutControl.class);
        if (request==null || !request.requestId().equals(event.eventId())
                || !request.releaseGroupId().equals(event.aggregateId())) return;
        // Same lock as observe/expire. A committed promotion cannot be undone by a delayed cancellation.
        var rows = db.query("""
                select plan,decision from rollout_groups where command_id=? and release_group_id=?
                and project_id=? and environment=? for update
                """,(rs,i) -> read(rs.getString(1),rs.getString(2)),request.commandId(),request.releaseGroupId(),
                request.projectId(),request.environment());
        if (rows.isEmpty()) return;
        var pending = rows.getFirst();
        var last = pending.last;
        if (last.manifestVersion()!=request.manifestVersion()) return;
        boolean cancel = request.operation()==GroupRolloutControl.Operation.CANCEL;
        // Observations advance revision while an API request is in flight. Only recovery requires exact equality.
        Outcome outcome;
        if (request.expectedRevision()>last.revision() || !cancel && request.expectedRevision()!=last.revision())
            outcome = Outcome.STALE;
        else if (cancel ? last.phase()==STARTING || last.phase()==SWITCHING : last.phase()==ROLLBACK_FAILED)
            outcome = Outcome.APPLIED;
        else outcome = Outcome.TOO_LATE;
        long revision = outcome==Outcome.APPLIED ? last.revision()+1 : last.revision();
        var result = new GroupRolloutControl.Result(request,outcome,revision);
        var response = DomainEvent.of("GroupRolloutControlResult",last.releaseGroupId(),last.releaseGroupId(),result);
        int inserted = db.update("""
                insert into rollout_controls(request_id,command_id,response) values (?,?,?::jsonb)
                on conflict do nothing
                """,request.requestId(),request.commandId(),encode(response));
        if (inserted==1 && outcome==Outcome.APPLIED)
            save(pending.rollout.rollback(cancel ? GroupRolloutEvent.Failure.CANCELLED : last.errorCode()));
    }

    @Scheduled(fixedDelay = 500)
    @Transactional
    public void publishControl() throws Exception {
        var pending = db.queryForList("""
                select response from rollout_controls where published_at is null
                order by created_at limit 1 for update skip locked
                """,String.class);
        if (pending.isEmpty()) return;
        var type = json.getTypeFactory().constructParametricType(DomainEvent.class,GroupRolloutControl.Result.class);
        DomainEvent<GroupRolloutControl.Result> event = json.readValue(pending.getFirst(),type);
        kafka.send(KafkaTopics.GROUP_ROLLOUT_CONTROL_RESULTS,event.aggregateId().toString(),event)
                .get(10,TimeUnit.SECONDS);
        db.update("update rollout_controls set published_at=now() where request_id=?",event.payload().request().requestId());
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
            if (last.phase() == STARTING || last.phase() == SWITCHING) save(current.rollout.rollback(GroupRolloutEvent.Failure.TIMEOUT));
            else save(current.rollout.observe(last,new GroupRuntimeResult(last.commandId(),last.releaseGroupId(),
                    last.revision(),GroupRuntimeResult.Outcome.ERROR,java.util.Map.of()),Instant.now()));
        }
    }

    private Timestamp expires(GroupRolloutEvent decision) {
        if (decision.phase() == SWITCHING) return Timestamp.from(Instant.now().plusSeconds(GroupRolloutEvent.SWITCH_SECONDS));
        if (decision.phase() == ROLLING_BACK) return Timestamp.from(Instant.now().plusSeconds(180));
        if (decision.phase() != STARTING) return null;
        return Timestamp.from(decision.services().values().stream().map(GroupRolloutEvent.Service::deadline)
                .filter(java.util.Objects::nonNull).min(Instant::compareTo).orElseThrow());
    }

    private void save(GroupRolloutEvent decision) {
        if (decision.phase()==HEALTHY) {
            db.queryForList("select 1 from rollout_projects where project_id=? and environment=? for update",
                    decision.projectId(),decision.environment());
            if (decision.previous()!=null && db.update("""
                    update rollout_groups set stable=false where command_id=? and stable
                    and project_id=? and environment=?
                    """,decision.previous().commandId(),decision.projectId(),decision.environment())!=1)
                throw new IllegalStateException("Stable release changed during promotion");
        }
        db.update("""
                update rollout_groups set stable=?,decision=?::jsonb,phase=?,expires_at=?,published_at=null,updated_at=now()
                where command_id=?
                """,decision.phase()==HEALTHY,envelope(decision),decision.phase().name(),expires(decision),decision.commandId());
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
