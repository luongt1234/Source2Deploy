package com.source2deploy.monitoringservice.runtime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.manifest.GroupRolloutEvent;
import com.source2deploy.event.runtime.GroupRuntimeAlert;
import com.source2deploy.event.runtime.GroupRuntimeAlert.Reason;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.concurrent.TimeUnit;

@Component
@EnableScheduling
public class RolloutAlerts {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final KafkaTemplate<String,Object> kafka;

    RolloutAlerts(JdbcTemplate db, ObjectMapper json, KafkaTemplate<String,Object> kafka) {
        this.db = db;
        this.json = json;
        this.kafka = kafka;
    }

    @Transactional
    @KafkaListener(topics = KafkaTopics.GROUP_ROLLOUT_EVENTS, groupId = "monitoring-rollout-alerts")
    public void capture(DomainEvent<?> event) throws JsonProcessingException {
        if (event==null || event.version()!=1 || !"GroupRolloutEvent".equals(event.eventType())
                || event.occurredAt()==null || event.eventId()==null || event.aggregateId()==null
                || !event.aggregateId().equals(event.correlationId())) return;
        GroupRolloutEvent p;
        try {
            p = json.convertValue(event.payload(),GroupRolloutEvent.class);
        } catch (IllegalArgumentException malformed) {
            return;
        }
        if (p==null || !event.aggregateId().equals(p.releaseGroupId()) || p.commandId()==null
                || p.projectId()==null || p.environment()==null || !p.environment().matches("[A-Za-z0-9._-]{1,50}")
                || p.revision()<1 || p.manifestVersion()<1 || p.phase()==null) return;
        // Timeout can survive in the terminal decision even if the intermediate event was missed.
        switch (p.phase()) {
            case ROLLING_BACK, ROLLED_BACK, ROLLBACK_FAILED -> {
                if (p.errorCode()==GroupRolloutEvent.Failure.TIMEOUT)
                    enqueue(p,event.occurredAt(),Reason.ROLLOUT_TIMEOUT);
                if (p.phase()==GroupRolloutEvent.Phase.ROLLBACK_FAILED)
                    enqueue(p,event.occurredAt(),Reason.ROLLBACK_FAILED);
            }
            default -> { }
        }
    }

    private void enqueue(GroupRolloutEvent p, Instant time, Reason reason) throws JsonProcessingException {
        var alert = new GroupRuntimeAlert(p.commandId(),p.releaseGroupId(),p.projectId(),p.environment(),
                p.manifestVersion(),p.revision(),time,reason);
        var envelope = DomainEvent.of("GroupRuntimeAlert",p.releaseGroupId(),p.releaseGroupId(),alert);
        db.update("""
                insert into rollout_alerts(command_id,reason,event_id,envelope) values (?,?,?,?::jsonb)
                on conflict (command_id,reason) do nothing
                """,p.commandId(),reason.name(),envelope.eventId(),json.writeValueAsString(envelope));
    }

    @Transactional
    @Scheduled(fixedDelay = 500)
    public void publish() throws Exception {
        var pending = db.queryForList("""
                select envelope from rollout_alerts where published_at is null
                order by created_at,event_id limit 1 for update skip locked
                """,String.class);
        if (pending.isEmpty()) return;
        var type = json.getTypeFactory().constructParametricType(DomainEvent.class,GroupRuntimeAlert.class);
        DomainEvent<GroupRuntimeAlert> event = json.readValue(pending.getFirst(),type);
        kafka.send(KafkaTopics.GROUP_RUNTIME_ALERTS,event.aggregateId().toString(),event).get(10,TimeUnit.SECONDS);
        db.update("update rollout_alerts set published_at=now() where event_id=?",event.eventId());
    }
}
