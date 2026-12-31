package com.source2deploy.projectservice.infrastructure.messaging.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Relays pending project_outbox_events to Kafka using FOR UPDATE SKIP LOCKED for safe multi-replica execution.
 */
@Component
public class ProjectOutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(ProjectOutboxRelay.class);

    private record Row(UUID id, String topic, String partitionKey, String eventType, String payload, int attempts) {}

    private final JdbcTemplate db;
    private final TransactionTemplate transactions;
    private final KafkaTemplate<String, Object> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final int batchSize;
    private final int maxAttempts;

    public ProjectOutboxRelay(
            JdbcTemplate db,
            TransactionTemplate transactions,
            KafkaTemplate<String, Object> kafkaTemplate,
            ObjectMapper objectMapper,
            @Value("${project.outbox.relay-enabled:true}") boolean enabled,
            @Value("${project.outbox.batch-size:50}") int batchSize,
            @Value("${project.outbox.max-attempts:10}") int maxAttempts) {
        this.db = db;
        this.transactions = transactions;
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.enabled = enabled;
        this.batchSize = Math.max(1, batchSize);
        this.maxAttempts = Math.max(1, maxAttempts);
    }

    @Scheduled(fixedDelayString = "${project.outbox.poll-ms:1000}")
    public void poll() {
        if (!enabled) {
            return;
        }
        relayBatch();
    }

    public int relayBatch() {
        Integer sent = transactions.execute(status -> {
            List<Row> rows = db.query("""
                    SELECT id, topic, partition_key, event_type, payload, attempts
                    FROM project_outbox_events
                    WHERE status = 'PENDING' AND next_attempt_at <= now()
                    ORDER BY created_at ASC
                    LIMIT ?
                    FOR UPDATE SKIP LOCKED
                    """, (rs, i) -> new Row(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getString(4),
                    rs.getString(5),
                    rs.getInt(6)), batchSize);

            int published = 0;
            for (Row row : rows) {
                try {
                    DomainEvent<?> event = objectMapper.readValue(row.payload(), DomainEvent.class);
                    kafkaTemplate.send(row.topic(), row.partitionKey(), event).get(10, TimeUnit.SECONDS);
                    db.update("""
                            UPDATE project_outbox_events
                            SET status = 'PUBLISHED', published_at = now(), last_error = NULL
                            WHERE id = ?
                            """, row.id());
                    published++;
                } catch (Exception ex) {
                    int nextAttempts = row.attempts() + 1;
                    boolean deadLetter = nextAttempts >= maxAttempts;
                    long delaySeconds = Math.min(300L, 1L << Math.min(8, nextAttempts));
                    String err = ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage();
                    if (err.length() > 480) {
                        err = err.substring(0, 480);
                    }
                    log.warn("Failed to relay project outbox event {} ({}), attempt {}/{}: {}",
                            row.id(), row.eventType(), nextAttempts, maxAttempts, err);
                    if (deadLetter) {
                        db.update("""
                                UPDATE project_outbox_events
                                SET status = 'DEAD_LETTER',
                                    attempts = ?,
                                    last_error = ?
                                WHERE id = ?
                                """, nextAttempts, err, row.id());
                    } else {
                        db.update("""
                                UPDATE project_outbox_events
                                SET attempts = ?,
                                    next_attempt_at = now() + (? * interval '1 second'),
                                    last_error = ?
                                WHERE id = ?
                                """, nextAttempts, delaySeconds, err, row.id());
                    }
                }
            }
            return published;
        });
        return sent != null ? sent : 0;
    }
}
