package com.source2deploy.deploymentservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.deploymentservice.application.port.input.DeploymentWorkflowUseCase;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.analysis.AnalysisCompletedEvent;
import com.source2deploy.event.analysis.AnalysisFailedEvent;
import com.source2deploy.event.build.BuildCompletedEvent;
import com.source2deploy.event.build.BuildFailedEvent;
import com.source2deploy.event.deploy.ReleaseCompletedEvent;
import com.source2deploy.event.deploy.ReleaseFailedEvent;
import com.source2deploy.event.infrastructure.InfrastructureFailedEvent;
import com.source2deploy.event.infrastructure.InfrastructureReadyEvent;
import com.source2deploy.event.registry.ImagePushedEvent;
import com.source2deploy.event.source.SourceFetchFailedEvent;
import com.source2deploy.event.source.SourceFetchedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * Thin Kafka consumer adapter: validates event payloads and delegates workflow state transitions
 * to {@link DeploymentWorkflowUseCase}.
 */
@Component
public class DeploymentChoreographyConsumer {

    private static final Logger log = LoggerFactory.getLogger(DeploymentChoreographyConsumer.class);

    private final DeploymentWorkflowUseCase workflowUseCase;
    private final ObjectMapper objectMapper;

    public DeploymentChoreographyConsumer(DeploymentWorkflowUseCase workflowUseCase,
                                          ObjectMapper objectMapper) {
        this.workflowUseCase = workflowUseCase;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(topics = KafkaTopics.SOURCE_EVENTS, groupId = "deployment-service-group")
    public void handleSourceEvents(DomainEvent<?> event) {
        if (event == null || event.payload() == null) {
            return;
        }
        if ("SourceFetchedEvent".equals(event.eventType())) {
            SourceFetchedEvent payload = objectMapper.convertValue(event.payload(), SourceFetchedEvent.class);
            Objects.requireNonNull(payload.deploymentId(), "deploymentId is required");
            log.info("Received SourceFetchedEvent eventId={} deploymentId={} executionId={}",
                    event.eventId(), payload.deploymentId(), payload.stageExecutionId());
            workflowUseCase.handleSourceFetched(
                    event.eventId(),
                    payload.deploymentId(),
                    payload.stageExecutionId(),
                    payload.sourceSnapshotId(),
                    payload.commitHash(),
                    payload.storagePath(), payload.archiveChecksum(), payload.sizeBytes()
            );
        } else if ("SourceFetchFailedEvent".equals(event.eventType())) {
            SourceFetchFailedEvent payload = objectMapper.convertValue(event.payload(), SourceFetchFailedEvent.class);
            Objects.requireNonNull(payload.deploymentId(), "deploymentId is required");
            log.warn("Received SourceFetchFailedEvent eventId={} deploymentId={}", event.eventId(), payload.deploymentId());
            workflowUseCase.handleSourceFetchFailed(
                    event.eventId(),
                    payload.deploymentId(),
                    payload.stageExecutionId(),
                    payload.errorCode(),
                    payload.reason()
            );
        }
    }

    @KafkaListener(topics = KafkaTopics.ANALYSIS_EVENTS, groupId = "deployment-service-group")
    public void handleAnalysisEvents(DomainEvent<?> event) {
        if (event == null || event.payload() == null) {
            return;
        }
        if ("AnalysisCompletedEvent".equals(event.eventType())) {
            AnalysisCompletedEvent payload = objectMapper.convertValue(event.payload(), AnalysisCompletedEvent.class);
            Objects.requireNonNull(payload.deploymentId(), "deploymentId is required");
            log.info("Received AnalysisCompletedEvent eventId={} deploymentId={} executionId={}",
                    event.eventId(), payload.deploymentId(), payload.stageExecutionId());
            workflowUseCase.handleAnalysisCompleted(
                    event.eventId(),
                    payload.deploymentId(),
                    payload.stageExecutionId(),
                    payload.analysisJobId(),
                    payload.buildTool(),
                    payload.dockerfilePath(),
                    payload.port(),
                    payload.buildPlan()
            );
        } else if ("AnalysisFailedEvent".equals(event.eventType())) {
            AnalysisFailedEvent payload = objectMapper.convertValue(event.payload(), AnalysisFailedEvent.class);
            Objects.requireNonNull(payload.deploymentId(), "deploymentId is required");
            workflowUseCase.handleAnalysisFailed(
                    event.eventId(),
                    payload.deploymentId(),
                    payload.stageExecutionId(),
                    payload.errorCode(),
                    payload.reason()
            );
        }
    }

    @KafkaListener(topics = KafkaTopics.BUILD_EVENTS, groupId = "deployment-service-group")
    public void handleBuildEvents(DomainEvent<?> event) {
        if (event == null || event.payload() == null) {
            return;
        }
        if ("BuildCompletedEvent".equals(event.eventType())) {
            BuildCompletedEvent payload = objectMapper.convertValue(event.payload(), BuildCompletedEvent.class);
            if (payload.group() != null) return;
            Objects.requireNonNull(payload.deploymentId(), "deploymentId is required");
            log.info("Received BuildCompletedEvent eventId={} deploymentId={} digest={}",
                    event.eventId(), payload.deploymentId(), payload.imageDigest());
            workflowUseCase.handleBuildCompleted(
                    event.eventId(),
                    payload.deploymentId(),
                    payload.stageExecutionId(),
                    payload.buildJobId(),
                    payload.imageRepository(),
                    payload.imageTag(),
                    payload.imageDigest()
            );
        } else if ("BuildFailedEvent".equals(event.eventType())) {
            BuildFailedEvent payload = objectMapper.convertValue(event.payload(), BuildFailedEvent.class);
            if (payload.group() != null) return;
            Objects.requireNonNull(payload.deploymentId(), "deploymentId is required");
            workflowUseCase.handleBuildFailed(
                    event.eventId(),
                    payload.deploymentId(),
                    payload.stageExecutionId(),
                    payload.buildJobId(),
                    payload.errorCode(),
                    payload.reason()
            );
        }
    }

    @KafkaListener(topics = KafkaTopics.REGISTRY_EVENTS, groupId = "deployment-service-group")
    public void handleRegistryEvents(DomainEvent<?> event) {
        if (event == null || event.payload() == null) {
            return;
        }
        if ("ImagePushedEvent".equals(event.eventType())) {
            ImagePushedEvent payload = objectMapper.convertValue(event.payload(), ImagePushedEvent.class);
            if (payload.group() != null) return;
            workflowUseCase.handleImagePushed(event.eventId(), payload.deploymentId(), payload.imageDigest());
        }
    }

    @KafkaListener(topics = KafkaTopics.INFRASTRUCTURE_EVENTS, groupId = "deployment-service-group")
    public void handleInfrastructureEvents(DomainEvent<?> event) {
        if (event == null || event.payload() == null) {
            return;
        }
        if ("InfrastructureReadyEvent".equals(event.eventType())) {
            InfrastructureReadyEvent payload = objectMapper.convertValue(event.payload(), InfrastructureReadyEvent.class);
            Objects.requireNonNull(payload.deploymentId(), "deploymentId is required");
            log.info("Received InfrastructureReadyEvent eventId={} deploymentId={}",
                    event.eventId(), payload.deploymentId());
            workflowUseCase.handleInfrastructureReady(
                    event.eventId(),
                    payload.deploymentId(),
                    payload.stageExecutionId(),
                    payload.ecsClusterArn(),
                    payload.targetGroupArn(),
                    payload.albDnsName()
            );
        } else if ("InfrastructureFailedEvent".equals(event.eventType())) {
            InfrastructureFailedEvent payload = objectMapper.convertValue(event.payload(), InfrastructureFailedEvent.class);
            Objects.requireNonNull(payload.deploymentId(), "deploymentId is required");
            workflowUseCase.handleInfrastructureFailed(
                    event.eventId(),
                    payload.deploymentId(),
                    payload.stageExecutionId(),
                    payload.errorCode(),
                    payload.reason()
            );
        }
    }

    @KafkaListener(topics = KafkaTopics.DEPLOY_EVENTS, groupId = "deployment-service-group")
    public void handleDeployEvents(DomainEvent<?> event) {
        if (event == null || event.payload() == null) {
            return;
        }
        if ("ReleaseCompletedEvent".equals(event.eventType())) {
            ReleaseCompletedEvent payload = objectMapper.convertValue(event.payload(), ReleaseCompletedEvent.class);
            Objects.requireNonNull(payload.deploymentId(), "deploymentId is required");
            log.info("Received ReleaseCompletedEvent eventId={} deploymentId={} releaseId={}",
                    event.eventId(), payload.deploymentId(), payload.releaseId());
            workflowUseCase.handleReleaseCompleted(
                    event.eventId(),
                    payload.deploymentId(),
                    payload.stageExecutionId(),
                    payload.releaseId(),
                    payload.liveUrl()
            );
        } else if ("ReleaseFailedEvent".equals(event.eventType())) {
            ReleaseFailedEvent payload = objectMapper.convertValue(event.payload(), ReleaseFailedEvent.class);
            Objects.requireNonNull(payload.deploymentId(), "deploymentId is required");
            workflowUseCase.handleReleaseFailed(
                    event.eventId(),
                    payload.deploymentId(),
                    payload.stageExecutionId(),
                    payload.releaseId(),
                    payload.errorCode(),
                    payload.reason()
            );
        }
    }
}
