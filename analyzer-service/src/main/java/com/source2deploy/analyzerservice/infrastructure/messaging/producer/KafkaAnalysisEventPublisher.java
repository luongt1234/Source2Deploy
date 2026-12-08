package com.source2deploy.analyzerservice.infrastructure.messaging.producer;

import com.source2deploy.analyzerservice.application.port.output.AnalysisEventPublisherPort;
import com.source2deploy.analyzerservice.domain.model.AnalysisJob;
import com.source2deploy.analyzerservice.domain.model.AnalysisResult;
import com.source2deploy.analyzerservice.domain.model.BuildConfiguration;
import com.source2deploy.analyzerservice.domain.model.BuildPlan;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.analysis.AnalysisCompletedEvent;
import com.source2deploy.event.analysis.AnalysisFailedEvent;
import com.source2deploy.event.analysis.BuildConfigurationDto;
import com.source2deploy.event.analysis.BuildPlanDto;
import com.source2deploy.event.analysis.BuildPlanMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
public class KafkaAnalysisEventPublisher implements AnalysisEventPublisherPort {

    private static final Logger log = LoggerFactory.getLogger(KafkaAnalysisEventPublisher.class);
    private static final long ACK_TIMEOUT_SECONDS = 15L;

    private final KafkaTemplate<String, Object> kafkaTemplate;

    public KafkaAnalysisEventPublisher(KafkaTemplate<String, Object> kafkaTemplate) {
        this.kafkaTemplate = kafkaTemplate;
    }

    @Override
    public void publishAnalysisCompleted(AnalysisJob job) {
        publishAnalysisCompleted(job, job.getStageExecutionId(), job.getSourceSnapshotId());
    }

    @Override
    public void publishAnalysisCompleted(AnalysisJob job, UUID stageExecutionId, UUID sourceSnapshotId) {
        AnalysisResult res = job.getResult();
        UUID eventId = job.getTerminalEventId() != null ? job.getTerminalEventId() : UUID.randomUUID();
        Instant occurredAt = job.getCompletedAt() != null ? job.getCompletedAt() : Instant.now();

        AnalysisCompletedEvent payload = new AnalysisCompletedEvent(
                job.getId(),
                job.getDeploymentId(),
                stageExecutionId,
                job.getProjectId(),
                sourceSnapshotId,
                res.detectedLanguage(),
                res.detectedFramework(),
                res.runtimeVersion(),
                res.buildTool(),
                res.port(),
                res.dockerfilePath(),
                toBuildPlanDto(res.buildPlan()),
                occurredAt
        );

        DomainEvent<AnalysisCompletedEvent> event = new DomainEvent<>(
                eventId,
                "AnalysisCompletedEvent",
                job.getDeploymentId(),
                job.getDeploymentId(),
                occurredAt,
                1,
                payload
        );

        log.info("Publishing AnalysisCompletedEvent eventId={} deployment={} executionId={}",
                eventId, job.getDeploymentId(), stageExecutionId);
        sendAndWaitAck(job.getDeploymentId().toString(), event);
    }

    @Override
    public void publishAnalysisFailed(AnalysisJob job, String reason) {
        publishAnalysisFailed(job, job.getStageExecutionId(),
                job.getErrorCode() != null ? job.getErrorCode() : "ANALYSIS_FAILED", reason);
    }

    @Override
    public void publishAnalysisFailed(AnalysisJob job, UUID stageExecutionId, String errorCode, String reason) {
        UUID eventId = job.getTerminalEventId() != null ? job.getTerminalEventId() : UUID.randomUUID();
        Instant occurredAt = job.getCompletedAt() != null ? job.getCompletedAt() : Instant.now();

        AnalysisFailedEvent payload = new AnalysisFailedEvent(
                job.getId(),
                job.getDeploymentId(),
                stageExecutionId,
                job.getProjectId(),
                errorCode != null ? errorCode : "ANALYSIS_FAILED",
                reason,
                occurredAt
        );

        DomainEvent<AnalysisFailedEvent> event = new DomainEvent<>(
                eventId,
                "AnalysisFailedEvent",
                job.getDeploymentId(),
                job.getDeploymentId(),
                occurredAt,
                1,
                payload
        );

        log.info("Publishing AnalysisFailedEvent eventId={} deployment={} errorCode={}",
                eventId, job.getDeploymentId(), payload.errorCode());
        sendAndWaitAck(job.getDeploymentId().toString(), event);
    }

    private void sendAndWaitAck(String key, DomainEvent<?> event) {
        try {
            kafkaTemplate.send(KafkaTopics.ANALYSIS_EVENTS, key, event)
                    .get(ACK_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for Kafka ack", ex);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to publish " + event.eventType() + " to Kafka", ex);
        }
    }

    private BuildPlanDto toBuildPlanDto(BuildPlan plan) {
        if (plan == null) {
            return null;
        }
        BuildConfiguration cfg = plan.buildConfiguration();
        BuildConfigurationDto cfgDto = cfg != null
                ? new BuildConfigurationDto(
                        cfg.baseImage(),
                        cfg.buildCommand(),
                        cfg.runCommand(),
                        cfg.targetPort(),
                        cfg.buildArgs())
                : null;
        return new BuildPlanDto(
                plan.schemaVersion(),
                plan.sourceSnapshotId(),
                plan.appRoot(),
                plan.buildContext(),
                BuildPlanMode.valueOf(plan.mode().name()),
                plan.dockerfilePath(),
                cfgDto,
                plan.targetPort()
        );
    }
}
