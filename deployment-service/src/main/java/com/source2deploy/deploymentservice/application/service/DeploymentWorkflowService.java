package com.source2deploy.deploymentservice.application.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.deploymentservice.application.port.input.DeploymentWorkflowUseCase;
import com.source2deploy.deploymentservice.application.port.output.DeploymentEventPublisherPort;
import com.source2deploy.deploymentservice.application.port.output.DeploymentInboxPort;
import com.source2deploy.deploymentservice.application.port.output.DeploymentOutboxPort;
import com.source2deploy.deploymentservice.application.port.output.EnvironmentVariablesPort;
import com.source2deploy.common.persistence.TransactionPort;
import com.source2deploy.deploymentservice.domain.model.Deployment;
import com.source2deploy.deploymentservice.domain.model.DeploymentStage;
import com.source2deploy.deploymentservice.domain.model.DeploymentStatus;
import com.source2deploy.deploymentservice.domain.repository.DeploymentRepository;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.analysis.AnalysisRequestedEvent;
import com.source2deploy.event.analysis.BuildPlanDto;
import com.source2deploy.event.build.BuildRequestedEvent;
import com.source2deploy.event.deploy.ApplicationDeployRequestedEvent;
import com.source2deploy.event.infrastructure.InfrastructureRequestedEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.OptimisticLockingFailureException;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Coordinates idempotent workflow transitions inside a single PostgreSQL transaction
 * (inbox dedup + optimistic locking retry + deployment update + outbox enqueue).
 */
public class DeploymentWorkflowService implements DeploymentWorkflowUseCase {

    private static final Logger log = LoggerFactory.getLogger(DeploymentWorkflowService.class);
    private static final String CONSUMER_NAME = "deployment-choreography";
    private static final int MAX_OPTIMISTIC_RETRIES = 3;

    private final DeploymentRepository deploymentRepository;
    private final DeploymentInboxPort inboxPort;
    private final DeploymentOutboxPort outboxPort;
    private final DeploymentEventPublisherPort eventPublisherPort;
    private final EnvironmentVariablesPort environmentVariablesPort;
    private final TransactionPort transactionPort;
    private final Clock clock;
    private final Duration stageTimeout;

    public DeploymentWorkflowService(DeploymentRepository deploymentRepository,
                                     DeploymentInboxPort inboxPort,
                                     DeploymentOutboxPort outboxPort,
                                     DeploymentEventPublisherPort eventPublisherPort,
                                     EnvironmentVariablesPort environmentVariablesPort,
                                     TransactionPort transactionPort,
                                     Clock clock,
                                     Duration stageTimeout) {
        this.deploymentRepository = deploymentRepository;
        this.inboxPort = inboxPort;
        this.outboxPort = outboxPort;
        this.eventPublisherPort = eventPublisherPort;
        this.environmentVariablesPort = environmentVariablesPort;
        this.transactionPort = transactionPort;
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.stageTimeout = stageTimeout != null ? stageTimeout : Duration.ofMinutes(15);
    }

    @Override
    public void handleSourceFetched(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                                    UUID snapshotId, String commitHash, String storagePath, String checksum, Long size) {
        processEvent(eventId, deploymentId, "SourceFetchedEvent", stageExecutionId,
                DeploymentStatus.FETCHING_SOURCE, deployment -> {
                    Instant now = clock.instant();
                    deployment.snapshotIntegrity(checksum, size);
                    DeploymentStage next = deployment.completeSourceFetch(
                            stageExecutionId, snapshotId, commitHash, storagePath, now, now.plus(stageTimeout));
                    deploymentRepository.save(deployment);

                    UUID commandId = UUID.randomUUID();
                    AnalysisRequestedEvent cmd = new AnalysisRequestedEvent(
                            commandId,
                            deployment.getId(),
                            next.stageExecutionId(),
                            deployment.getProjectId(),
                            snapshotId,
                            deployment.getRepositoryUrl(),
                            deployment.getBranch(),
                            deployment.getCommitHash(),
                            storagePath, null, now, checksum, size
                    );
                    outboxPort.enqueue(commandId, deployment.getId(), next.stageExecutionId(),
                            KafkaTopics.ANALYSIS_EVENTS, deployment.getId().toString(), "AnalysisRequestedEvent", cmd);
                });
    }

    @Override
    public void handleSourceFetchFailed(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                                        String errorCode, String reason) {
        handleFailure(eventId, deploymentId, stageExecutionId, "SourceFetchFailedEvent",
                DeploymentStage.STAGE_SOURCE_FETCH, errorCode, reason);
    }

    private static final ObjectMapper PLAN_MAPPER = new ObjectMapper();

    @Override
    public void handleAnalysisCompleted(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                                        UUID analysisJobId, String buildTool, String dockerfilePath, int port,
                                        BuildPlanDto buildPlan) {
        processEvent(eventId, deploymentId, "AnalysisCompletedEvent", stageExecutionId,
                DeploymentStatus.ANALYZING, deployment -> {
                    Instant now = clock.instant();
                    String buildPlanJson = serializeBuildPlan(buildPlan);
                    String effectiveDockerfilePath = buildPlan != null ? buildPlan.dockerfilePath() : dockerfilePath;
                    int effectivePort = buildPlan != null && buildPlan.targetPort() > 0 ? buildPlan.targetPort() : port;
                    DeploymentStage next = deployment.completeAnalysis(
                            stageExecutionId, analysisJobId, buildTool, effectiveDockerfilePath, effectivePort,
                            buildPlanJson, now, now.plus(stageTimeout));
                    UUID buildJobId = UUID.randomUUID();
                    deployment.assignBuildJob(buildJobId);
                    deploymentRepository.save(deployment);
                    BuildRequestedEvent cmd = new BuildRequestedEvent(
                            buildJobId,
                            deployment.getId(),
                            next.stageExecutionId(),
                            deployment.getProjectId(),
                            deployment.getSourceSnapshotId(),
                            deployment.getRepositoryUrl(),
                            deployment.getBranch(),
                            deployment.getCommitHash(),
                            deployment.getSourceStoragePath(),
                            deployment.getDockerfilePath(),
                            deployment.getBuildTool(),
                            buildPlan, now, deployment.getArchiveChecksum(), deployment.getArchiveSize(),
                            next.deadlineAt(), deployment.getCreatedBy()
                    );
                    outboxPort.enqueue(buildJobId, deployment.getId(), next.stageExecutionId(),
                            KafkaTopics.BUILD_EVENTS, deployment.getId().toString(), "BuildRequestedEvent", cmd);
                });
    }

    private String serializeBuildPlan(BuildPlanDto buildPlan) {
        if (buildPlan == null) {
            return null;
        }
        try {
            return PLAN_MAPPER.writeValueAsString(buildPlan);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize BuildPlanDto", ex);
        }
    }

    @Override
    public void handleAnalysisFailed(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                                     String errorCode, String reason) {
        handleFailure(eventId, deploymentId, stageExecutionId, "AnalysisFailedEvent",
                DeploymentStage.STAGE_SOURCE_ANALYSIS, errorCode, reason);
    }

    @Override
    public void handleBuildCompleted(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                                     UUID buildJobId, String imageRepository, String imageTag, String imageDigest) {
        processEvent(eventId, deploymentId, "BuildCompletedEvent", stageExecutionId,
                DeploymentStatus.BUILDING, deployment -> {
                    Instant now = clock.instant();
                    if (deployment.getBuildJobId() != null && !deployment.getBuildJobId().equals(buildJobId)) {
                        throw new IllegalArgumentException("Build job does not match active deployment");
                    }
                    DeploymentStage next = deployment.completeBuild(
                            stageExecutionId, buildJobId, imageRepository, imageTag, imageDigest, now, now.plus(stageTimeout));
                    deploymentRepository.save(deployment);

                    UUID commandId = UUID.randomUUID();
                    int port = deployment.getContainerPort() != null ? deployment.getContainerPort() : 8080;
                    InfrastructureRequestedEvent cmd = new InfrastructureRequestedEvent(
                            commandId,
                            deployment.getId(),
                            next.stageExecutionId(),
                            deployment.getProjectId(),
                            deployment.getEnvironment(),
                            port,
                            now
                    );
                    outboxPort.enqueue(commandId, deployment.getId(), next.stageExecutionId(),
                            KafkaTopics.INFRASTRUCTURE_EVENTS, deployment.getId().toString(),
                            "InfrastructureRequestedEvent", cmd);
                });
    }

    @Override
    public void handleBuildFailed(UUID eventId, UUID deploymentId, UUID stageExecutionId, UUID buildJobId,
                                  String errorCode, String reason) {
        handleFailure(eventId, deploymentId, stageExecutionId, "BuildFailedEvent",
                DeploymentStage.STAGE_CONTAINER_BUILD, errorCode, reason, buildJobId);
    }

    @Override
    public void handleImagePushed(UUID eventId, UUID deploymentId, String imageDigest) {
        executeWithOptimisticRetry(() -> transactionPort.executeInTransaction(() -> {
            if (inboxPort.alreadyProcessed(CONSUMER_NAME, eventId)) {
                return null;
            }
            // ImagePushedEvent is informational only; BuildCompletedEvent is the sole build transition signal.
            inboxPort.recordProcessed(CONSUMER_NAME, eventId, deploymentId, "ImagePushedEvent", "AUDIT_ONLY");
            return null;
        }));
    }

    @Override
    public void handleInfrastructureReady(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                                          String clusterArn, String targetGroupArn, String albDnsName) {
        processEvent(eventId, deploymentId, "InfrastructureReadyEvent", stageExecutionId,
                DeploymentStatus.PROVISIONING_INFRA, deployment -> {
                    Instant now = clock.instant();
                    DeploymentStage next = deployment.completeInfrastructure(
                            stageExecutionId, clusterArn, targetGroupArn, albDnsName, now, now.plus(stageTimeout));
                    deploymentRepository.save(deployment);

                    UUID commandId = UUID.randomUUID();
                    int port = deployment.getContainerPort() != null ? deployment.getContainerPort() : 8080;
                    String imageUrl = com.source2deploy.event.build.ImageReference.resolve(
                            deployment.getImageRepository(), deployment.getImageTag(), deployment.getImageDigest());
                    Map<String, String> envRefs = environmentVariablesPort.resolveSecretReferences(deployment.getId());

                    ApplicationDeployRequestedEvent cmd = new ApplicationDeployRequestedEvent(
                            commandId,
                            deployment.getId(),
                            next.stageExecutionId(),
                            deployment.getProjectId(),
                            deployment.getEnvironment(),
                            imageUrl,
                            deployment.getImageDigest(),
                            clusterArn,
                            targetGroupArn,
                            albDnsName,
                            port,
                            envRefs,
                            now
                    );
                    outboxPort.enqueue(commandId, deployment.getId(), next.stageExecutionId(),
                            KafkaTopics.DEPLOY_EVENTS, deployment.getId().toString(),
                            "ApplicationDeployRequestedEvent", cmd);
                });
    }

    @Override
    public void handleInfrastructureFailed(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                                           String errorCode, String reason) {
        handleFailure(eventId, deploymentId, stageExecutionId, "InfrastructureFailedEvent",
                DeploymentStage.STAGE_INFRASTRUCTURE_PROVISIONING, errorCode, reason);
    }

    @Override
    public void handleReleaseCompleted(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                                       UUID releaseId, String liveUrl) {
        processEvent(eventId, deploymentId, "ReleaseCompletedEvent", stageExecutionId,
                DeploymentStatus.DEPLOYING, deployment -> {
                    Instant now = clock.instant();
                    deployment.completeRelease(stageExecutionId, releaseId, liveUrl, now);
                    Deployment saved = deploymentRepository.save(deployment);
                    eventPublisherPort.publishDeploymentCompleted(saved);
                });
    }

    @Override
    public void handleReleaseFailed(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                                    UUID releaseId, String errorCode, String reason) {
        handleFailure(eventId, deploymentId, stageExecutionId, "ReleaseFailedEvent",
                DeploymentStage.STAGE_APPLICATION_DEPLOYMENT, errorCode, reason);
    }

    @Override
    public int reconcileExpiredStages() {
        Instant now = clock.instant();
        List<Deployment> activeDeployments = deploymentRepository.findByStatusNotIn(
                List.of(DeploymentStatus.COMPLETED, DeploymentStatus.FAILED, DeploymentStatus.CANCELLED));

        int timedOutCount = 0;
        for (Deployment candidate : activeDeployments) {
            Optional<DeploymentStage> open = candidate.activeStage();
            if (open.isEmpty() || open.get().deadlineAt() == null || !open.get().deadlineAt().isBefore(now)) {
                continue;
            }
            boolean updated = executeWithOptimisticRetry(() -> transactionPort.executeInTransaction(() -> {
                Deployment fresh = deploymentRepository.findById(candidate.getId()).orElse(null);
                if (fresh == null || fresh.getStatus().isTerminal()) {
                    return false;
                }
                Optional<DeploymentStage> active = fresh.activeStage();
                if (active.isEmpty() || active.get().deadlineAt() == null || !active.get().deadlineAt().isBefore(now)) {
                    return false;
                }
                String stageName = active.get().stageName();
                String msg = "Stage " + stageName + " exceeded deadline at " + active.get().deadlineAt();
                fresh.timeoutActiveStage(msg, now);
                Deployment saved = deploymentRepository.save(fresh);
                eventPublisherPort.publishDeploymentFailed(saved, stageName, msg);
                return true;
            }));
            if (Boolean.TRUE.equals(updated)) {
                timedOutCount++;
            }
        }
        return timedOutCount;
    }

    private void handleFailure(UUID eventId, UUID deploymentId, UUID stageExecutionId,
                               String eventType, String stageName, String errorCode, String reason) {
        handleFailure(eventId, deploymentId, stageExecutionId, eventType, stageName, errorCode, reason, null);
    }

    private void handleFailure(UUID eventId, UUID deploymentId, UUID stageExecutionId, String eventType,
                               String stageName, String errorCode, String reason, UUID buildJobId) {
        executeWithOptimisticRetry(() -> transactionPort.executeInTransaction(() -> {
            if (inboxPort.alreadyProcessed(CONSUMER_NAME, eventId)) {
                return null;
            }
            Optional<Deployment> opt = deploymentRepository.findById(deploymentId);
            if (opt.isEmpty()) {
                inboxPort.recordProcessed(CONSUMER_NAME, eventId, deploymentId, eventType, "IGNORED_NOT_FOUND");
                return null;
            }
            Deployment deployment = opt.get();
            if (deployment.getStatus().isTerminal()) {
                inboxPort.recordProcessed(CONSUMER_NAME, eventId, deploymentId, eventType, "IGNORED_TERMINAL");
                return null;
            }
            if (stageExecutionId != null && !deployment.matchesActiveExecution(stageExecutionId)) {
                inboxPort.recordProcessed(CONSUMER_NAME, eventId, deploymentId, eventType, "IGNORED_STALE");
                return null;
            }
            if ("BuildFailedEvent".equals(eventType)
                    && ((buildJobId != null && deployment.getBuildJobId() != null
                        && !buildJobId.equals(deployment.getBuildJobId()))
                        || deployment.activeStage().filter(stage -> stageName.equals(stage.stageName())).isEmpty())) {
                inboxPort.recordProcessed(CONSUMER_NAME, eventId, deploymentId, eventType, "IGNORED_STALE");
                return null;
            }
            String safeReason = sanitizeErrorMessage(reason);
            if (deployment.getStatus() == DeploymentStatus.CANCEL_REQUESTED) {
                deployment.confirmCancelled("Cancelled while stage failed: " + safeReason, clock.instant());
                Deployment saved = deploymentRepository.save(deployment);
                eventPublisherPort.publishDeploymentFailed(saved, "CANCELLED", "Cancelled by user");
                inboxPort.recordProcessed(CONSUMER_NAME, eventId, deploymentId, eventType, "CANCELLED");
                return null;
            }
            deployment.failStage(stageExecutionId, stageName, errorCode, safeReason, clock.instant());
            Deployment saved = deploymentRepository.save(deployment);
            eventPublisherPort.publishDeploymentFailed(saved, stageName, safeReason);
            inboxPort.recordProcessed(CONSUMER_NAME, eventId, deploymentId, eventType, "APPLIED_FAILED");
            return null;
        }));
    }

    private void processEvent(UUID eventId,
                              UUID deploymentId,
                              String eventType,
                              UUID stageExecutionId,
                              DeploymentStatus expectedStatus,
                              java.util.function.Consumer<Deployment> transition) {
        executeWithOptimisticRetry(() -> transactionPort.executeInTransaction(() -> {
            if (inboxPort.alreadyProcessed(CONSUMER_NAME, eventId)) {
                return null;
            }
            Optional<Deployment> opt = deploymentRepository.findById(deploymentId);
            if (opt.isEmpty()) {
                inboxPort.recordProcessed(CONSUMER_NAME, eventId, deploymentId, eventType, "IGNORED_NOT_FOUND");
                return null;
            }
            Deployment deployment = opt.get();
            if (deployment.getStatus().isTerminal()) {
                log.info("Ignoring late {} eventId={} for terminal deployment {}", eventType, eventId, deploymentId);
                inboxPort.recordProcessed(CONSUMER_NAME, eventId, deploymentId, eventType, "IGNORED_TERMINAL");
                return null;
            }
            if (stageExecutionId != null && !deployment.matchesActiveExecution(stageExecutionId)) {
                inboxPort.recordProcessed(CONSUMER_NAME, eventId, deploymentId, eventType, "IGNORED_STALE");
                return null;
            }
            if (deployment.getStatus() == DeploymentStatus.CANCEL_REQUESTED) {
                deployment.confirmCancelled("Cancelled after worker stage completion", clock.instant());
                Deployment saved = deploymentRepository.save(deployment);
                eventPublisherPort.publishDeploymentFailed(saved, "CANCELLED", "Cancelled by user");
                inboxPort.recordProcessed(CONSUMER_NAME, eventId, deploymentId, eventType, "CANCELLED");
                return null;
            }
            boolean statusMatches = deployment.getStatus() == expectedStatus
                    || (expectedStatus == DeploymentStatus.BUILDING
                    && deployment.getStatus() == DeploymentStatus.PUSHING_IMAGE);
            if (!statusMatches) {
                log.warn("Ignoring out-of-order/stale {} eventId={} executionId={} deploymentId={} status={}",
                        eventType, eventId, stageExecutionId, deploymentId, deployment.getStatus());
                inboxPort.recordProcessed(CONSUMER_NAME, eventId, deploymentId, eventType, "IGNORED_STALE");
                return null;
            }

            transition.accept(deployment);
            inboxPort.recordProcessed(CONSUMER_NAME, eventId, deploymentId, eventType, "APPLIED");
            return null;
        }));
    }

    private <T> T executeWithOptimisticRetry(java.util.function.Supplier<T> work) {
        int attempt = 0;
        while (true) {
            try {
                return work.get();
            } catch (OptimisticLockingFailureException ex) {
                attempt++;
                if (attempt >= MAX_OPTIMISTIC_RETRIES) {
                    throw ex;
                }
                log.warn("Optimistic lock conflict (attempt {}/{}), re-reading deployment", attempt, MAX_OPTIMISTIC_RETRIES);
            }
        }
    }

    private String sanitizeErrorMessage(String reason) {
        if (reason == null || reason.isBlank()) {
            return "Stage execution failed";
        }
        String trimmed = reason.trim();
        return trimmed.length() > 500 ? trimmed.substring(0, 500) : trimmed;
    }
}
