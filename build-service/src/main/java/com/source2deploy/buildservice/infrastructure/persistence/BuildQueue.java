package com.source2deploy.buildservice.infrastructure.persistence;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.buildservice.application.port.output.BuildRunner;
import com.source2deploy.buildservice.application.port.output.BuildWorkStore;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.build.*;
import com.source2deploy.event.registry.ImagePushedEvent;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Repository
public class BuildQueue implements BuildWorkStore {
    public Details details(UUID jobId) {
        return db
                .query(
                        """
                        SELECT error_code, runner_mode, attempt, command->>'requestedBy'
                        FROM build_jobs WHERE id=?
                        """,
                        (rs, n) ->
                                new Details(
                                        rs.getString(1),
                                        rs.getString(2),
                                        rs.getInt(3),
                                        rs.getString(4)),
                        jobId)
                .stream()
                .findFirst()
                .orElse(new Details(null, null, 0, null));
    }

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final int lease;

    public BuildQueue(
            JdbcTemplate db, ObjectMapper json, @Value("${build.lease-seconds:60}") int lease) {
        this.db = db;
        this.json = json;
        this.lease = Math.max(lease, 6);
    }

    public void reject(UUID eventId, UUID jobId, String reason) {
        db.update(
                "INSERT INTO build_rejections(event_id,job_id,reason) VALUES (?,?,?) ON CONFLICT DO"
                        + " NOTHING",
                eventId == null ? UUID.randomUUID() : eventId,
                jobId,
                reason);
    }

    @Transactional
    public void accept(UUID eventId, BuildRequestedEvent request, String mode) {
        var id = request.buildJobId();
        if (id == null || request.projectId() == null || request.deploymentId() == null) {
            reject(eventId, id, "IDENTITY_MISSING");
            return;
        }
        String body = encode(request);
        Instant deadline =
                request.deadlineAt() != null
                        ? request.deadlineAt()
                        : (request.requestedAt() == null ? Instant.now() : request.requestedAt())
                                .plusSeconds(900);
        int added =
                db.update(
                        """
INSERT INTO build_jobs(id,deployment_id,project_id,status,stage_execution_id,command,deadline_at,runner_mode)
VALUES (?,?,?,'QUEUED',?,?::jsonb,?,?) ON CONFLICT DO NOTHING
""",
                        id,
                        request.deploymentId(),
                        request.projectId(),
                        request.stageExecutionId(),
                        body,
                        Timestamp.from(deadline),
                        mode);
        if (added == 0
                && !Boolean.TRUE.equals(
                        db.queryForObject(
                                "SELECT command = ?::jsonb AND runner_mode = ? FROM build_jobs"
                                        + " WHERE id = ?",
                                Boolean.class,
                                body,
                                mode,
                                id))) {
            reject(eventId, id, "CONFLICTING_COMMAND");
        }
    }

    @Transactional
    public void cancel(BuildCancelRequestedEvent request) {
        db.update(
                "INSERT INTO build_cancellations(job_id,deployment_id,stage_id,group_ref) VALUES (?,?,?,?::jsonb) ON CONFLICT DO NOTHING",
                request.buildJobId(),
                request.deploymentId(),
                request.stageExecutionId(), encode(request.group()));
        db.update(
                "UPDATE build_jobs SET available_at=now() WHERE id=? AND status='QUEUED' AND"
                        + " deployment_id=? AND stage_execution_id=?"
                        + " AND coalesce(command->'group','null'::jsonb)=?::jsonb",
                request.buildJobId(),
                request.deploymentId(),
                request.stageExecutionId(),
                encode(request.group()));
    }

    public Claim claim(String mode) {
        UUID token = UUID.randomUUID();
        return db.query(
                """
WITH next AS (
    SELECT id FROM build_jobs WHERE runner_mode=? AND
    ((status='QUEUED' AND (available_at<=now() OR deadline_at<=now()))
     OR (status='BUILDING' AND lease_until<=now()))
    ORDER BY available_at,id LIMIT 1 FOR UPDATE SKIP LOCKED
)
UPDATE build_jobs j SET status='BUILDING',started_at=COALESCE(started_at,now()),attempt=attempt+1,
    claim_token=?,lease_until=now()+?*interval '1 second',updated_at=now(),version=version+1
FROM next WHERE j.id=next.id RETURNING j.*
""",
                rs -> {
                    if (!rs.next()) return null;
                    try {
                        var request =
                                json.readValue(rs.getString("command"), BuildRequestedEvent.class);
                        String digest = rs.getString("push_digest");
                        return new Claim(
                                request,
                                token,
                                rs.getInt("attempt"),
                                rs.getTimestamp("started_at").toInstant(),
                                rs.getTimestamp("deadline_at").toInstant(),
                                digest == null
                                        ? null
                                        : new BuildRunner.Intent(
                                                rs.getString("push_repository"),
                                                digest,
                                                rs.getBytes("push_manifest"),
                                                rs.getLong("push_size")));
                    } catch (JsonProcessingException ex) {
                        throw new IllegalStateException("Invalid stored build command", ex);
                    }
                },
                mode,
                token,
                lease);
    }

    public boolean renew(Claim claim) {
        return db.update(
                        """
                        UPDATE build_jobs j SET lease_until=now()+?*interval '1 second'
                        WHERE id=? AND claim_token=? AND lease_until>now() AND deadline_at>now()
                        AND NOT EXISTS (SELECT 1 FROM build_cancellations c WHERE c.job_id=j.id
                           AND c.deployment_id=j.deployment_id AND c.stage_id=j.stage_execution_id
                           AND c.group_ref=coalesce(j.command->'group','null'::jsonb))
                        """,
                        lease,
                        claim.id(),
                        claim.token())
                == 1;
    }

    public void log(Claim claim, String step) {
        db.update(
                """
                UPDATE build_jobs SET build_logs=right(concat_ws(chr(10),build_logs,?),4096)
                WHERE id=? AND claim_token=? AND lease_until>now()
                """,
                step,
                claim.id(),
                claim.token());
    }

    public void beforePush(Claim claim, BuildRunner.Intent intent) {
        if (!renew(claim)
                || db.update(
                                """
UPDATE build_jobs SET push_manifest=?,push_size=?,push_repository=?,push_digest=? WHERE id=? AND claim_token=?
AND (push_digest IS NULL OR (push_digest=? AND push_repository=?))
""",
                                intent.manifest(),
                                intent.size(),
                                intent.repository(),
                                intent.digest(),
                                claim.id(),
                                claim.token(),
                                intent.digest(),
                                intent.repository())
                        != 1) {
            throw new BuildRunner.Failure("PUSH_INTENT_CONFLICT", false);
        }
    }

    @Transactional
    public void finish(Claim claim, BuildRunner.Image image, String error, boolean retry) {
        var cmd = claim.request();
        var id = claim.id();
        if (db.queryForList(
                        """
SELECT id FROM build_jobs WHERE id=? AND claim_token=? AND status='BUILDING'
AND lease_until>now() FOR UPDATE
""",
                        UUID.class,
                        id,
                        claim.token())
                .isEmpty()) return;
        Instant now = Instant.now();
        boolean cancelled =
                Boolean.TRUE.equals(
                        db.queryForObject(
                                """
SELECT EXISTS(SELECT 1 FROM build_cancellations WHERE job_id=? AND deployment_id=? AND stage_id=? AND group_ref=?::jsonb)
""",
                                Boolean.class,
                                id,
                                cmd.deploymentId(),
                                cmd.stageExecutionId(), encode(cmd.group())));
        if (cancelled) error = "BUILD_CANCELLED";
        else if (!now.isBefore(claim.deadline())) error = "BUILD_TIMEOUT";
        else if (retry && now.plusSeconds(1).isBefore(claim.deadline())) {
            int delay = Math.min(60, 1 << Math.min(6, claim.attempt()));
            db.update(
                    """
UPDATE build_jobs SET status='QUEUED',claim_token=NULL,lease_until=NULL,error_code=?,
 available_at=least(deadline_at,now()+(?+random())*interval '1 second'),updated_at=now(),
 version=version+1 WHERE id=?
""",
                    error,
                    delay,
                    id);
            return;
        }
        long duration = Math.max(0, Duration.between(claim.started(), now).toMillis());
        var group = cmd.group();
        String resultTopic = group == null ? KafkaTopics.BUILD_EVENTS : KafkaTopics.GROUP_BUILD_EVENTS;
        if (error != null) {
            db.update(
                    """
UPDATE build_jobs SET status=?,error_code=?,build_logs=right(concat_ws(chr(10),build_logs,?),4096),build_duration_ms=?,finished_at=now(),
claim_token=NULL,lease_until=NULL,updated_at=now(),version=version+1 WHERE id=?
""",
                    cancelled ? "CANCELLED" : "FAILED",
                    error,
                    error,
                    duration,
                    id);
            enqueue(
                    cmd,
                    resultTopic,
                    "BuildFailedEvent",
                    new BuildFailedEvent(
                            id,
                            cmd.deploymentId(),
                            cmd.stageExecutionId(),
                            cmd.projectId(),
                            error,
                            error,
                            null,
                            now,
                            group));
            return;
        }

        String url = image.repository() + ":" + image.tag();
        db.update(
                """
INSERT INTO container_images(id,build_job_id,deployment_id,project_id,repository_name,image_tag,
    image_digest,full_image_url,size_bytes) VALUES(?,?,?,?,?,?,?,?,?)
""",
                id,
                id,
                cmd.deploymentId(),
                cmd.projectId(),
                image.repository(),
                image.tag(),
                image.digest(),
                url,
                image.bytes());
        db.update(
                """
UPDATE build_jobs SET status='SUCCESS',image_tag=?,image_digest=?,build_duration_ms=?,
 build_logs=right(concat_ws(chr(10),build_logs,?),4096),
 error_code=NULL,finished_at=now(),claim_token=NULL,lease_until=NULL,updated_at=now(),version=version+1
 WHERE id=?
""",
                image.tag(),
                image.digest(),
                duration,
                image.logs(),
                id);
        enqueue(
                cmd,
                resultTopic,
                "BuildCompletedEvent",
                new BuildCompletedEvent(
                        id,
                        cmd.deploymentId(),
                        cmd.stageExecutionId(),
                        cmd.projectId(),
                        image.repository(),
                        image.tag(),
                        image.digest(),
                        duration,
                        now,
                        group));
        enqueue(
                cmd,
                group == null ? KafkaTopics.REGISTRY_EVENTS : KafkaTopics.GROUP_REGISTRY_EVENTS,
                "ImagePushedEvent",
                new ImagePushedEvent(
                        cmd.deploymentId(),
                        cmd.projectId(),
                        image.repository(),
                        image.digest(),
                        url,
                        now,
                        group == null ? null : id,
                        group == null ? null : cmd.stageExecutionId(),
                        group));
    }

    private void enqueue(BuildRequestedEvent cmd, String topic, String type, Object payload) {
        UUID correlationId = cmd.group() == null ? cmd.deploymentId() : cmd.group().releaseGroupId();
        var event = DomainEvent.of(type, cmd.deploymentId(), correlationId, payload);
        db.update(
                "INSERT INTO build_outbox(event_id,job_id,topic,envelope) VALUES (?,?,?,?)",
                event.eventId(),
                cmd.buildJobId(),
                topic,
                encode(event));
    }

    private String encode(Object value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot encode build event", ex);
        }
    }
}
