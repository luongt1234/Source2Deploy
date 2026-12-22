package com.source2deploy.buildservice.infrastructure.messaging.producer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;

import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
public class BuildOutboxRelay {
    private final JdbcTemplate db;
    private final KafkaTemplate<String, Object> kafka;
    private final ObjectMapper json;

    public BuildOutboxRelay(
            JdbcTemplate db, KafkaTemplate<String, Object> kafka, ObjectMapper json) {
        this.db = db;
        this.kafka = kafka;
        this.json = json;
    }

    private record Pending(UUID id, String topic, String body) {}

    @Scheduled(fixedDelayString = "${build.outbox-ms:500}", scheduler = "buildScheduler")
    public void publish() {
        var batch =
                db.query(
                        """
UPDATE build_outbox SET attempts=attempts+1,available_at=now()+interval '60 seconds'
WHERE event_id IN (SELECT event_id FROM build_outbox
    WHERE published_at IS NULL AND available_at<=now()
    ORDER BY available_at LIMIT 20 FOR UPDATE SKIP LOCKED)
RETURNING event_id,topic,envelope
""",
                        (rs, n) ->
                                new Pending(
                                        rs.getObject(1, UUID.class),
                                        rs.getString(2),
                                        rs.getString(3)));
        for (var row : batch) {
            try {
                var event = json.readValue(row.body(), DomainEvent.class);
                kafka.send(row.topic(), event.aggregateId().toString(), event)
                        .get(10, TimeUnit.SECONDS);
                db.update("UPDATE build_outbox SET published_at=now() WHERE event_id=?", row.id());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception ex) {
                db.update(
                        """
UPDATE build_outbox SET available_at=now()+least(300,power(2,least(attempts,9)))
*interval '1 second' WHERE event_id=?
""",
                        row.id());
                LoggerFactory.getLogger(getClass())
                        .warn(
                                "Build outbox {} pending retry: {}",
                                row.id(),
                                ex.getClass().getSimpleName());
            }
        }
    }
}
