package com.source2deploy.deploymentservice.application.service;

import com.source2deploy.deploymentservice.application.command.CreateDeploymentCommand;
import com.source2deploy.deploymentservice.application.dto.DeploymentDto;
import com.source2deploy.deploymentservice.application.port.input.CancelDeploymentUseCase;
import com.source2deploy.deploymentservice.application.port.input.CreateDeploymentUseCase;
import com.source2deploy.deploymentservice.application.port.input.GetDeploymentUseCase;
import com.source2deploy.deploymentservice.application.port.output.DeploymentEventPublisherPort;
import com.source2deploy.deploymentservice.application.port.output.DeploymentOutboxPort;
import com.source2deploy.deploymentservice.application.port.output.EnvironmentVariablesPort;
import com.source2deploy.deploymentservice.application.port.output.IdempotencyPort;
import com.source2deploy.common.exception.ConflictException;
import com.source2deploy.common.persistence.TransactionPort;
import com.source2deploy.deploymentservice.application.port.output.ProjectConcurrencyGuardPort;
import com.source2deploy.deploymentservice.domain.exception.DeploymentMessageCode;
import com.source2deploy.deploymentservice.domain.exception.DeploymentNotFoundException;
import com.source2deploy.deploymentservice.domain.model.Deployment;
import com.source2deploy.deploymentservice.domain.model.DeploymentStage;
import com.source2deploy.deploymentservice.domain.model.DeploymentStatus;
import com.source2deploy.deploymentservice.domain.repository.DeploymentRepository;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.source.SourceFetchRequestedEvent;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

public class DeploymentApplicationService
        implements CreateDeploymentUseCase, GetDeploymentUseCase, CancelDeploymentUseCase {

    private final DeploymentRepository deploymentRepository;
    private final DeploymentEventPublisherPort eventPublisherPort;
    private final DeploymentOutboxPort outboxPort;
    private final TransactionPort transactionPort;
    private final IdempotencyPort idempotencyPort;
    private final EnvironmentVariablesPort environmentVariablesPort;
    private final ProjectConcurrencyGuardPort concurrencyGuard;
    private final Clock clock;
    private final Duration stageTimeout;

    public DeploymentApplicationService(DeploymentRepository deploymentRepository,
                                        DeploymentEventPublisherPort eventPublisherPort,
                                        DeploymentOutboxPort outboxPort,
                                        TransactionPort transactionPort,
                                        IdempotencyPort idempotencyPort,
                                        EnvironmentVariablesPort environmentVariablesPort,
                                        Clock clock,
                                        Duration stageTimeout) {
        this(deploymentRepository, eventPublisherPort, outboxPort, transactionPort,
                idempotencyPort, environmentVariablesPort, projectId -> Optional.empty(), clock, stageTimeout);
    }

    public DeploymentApplicationService(DeploymentRepository deploymentRepository,
                                        DeploymentEventPublisherPort eventPublisherPort,
                                        DeploymentOutboxPort outboxPort,
                                        TransactionPort transactionPort,
                                        IdempotencyPort idempotencyPort,
                                        EnvironmentVariablesPort environmentVariablesPort,
                                        ProjectConcurrencyGuardPort concurrencyGuard,
                                        Clock clock,
                                        Duration stageTimeout) {
        this.deploymentRepository = deploymentRepository;
        this.eventPublisherPort = eventPublisherPort;
        this.outboxPort = outboxPort;
        this.transactionPort = transactionPort;
        this.idempotencyPort = idempotencyPort;
        this.environmentVariablesPort = environmentVariablesPort;
        this.concurrencyGuard = concurrencyGuard != null ? concurrencyGuard : projectId -> Optional.empty();
        this.clock = clock != null ? clock : Clock.systemUTC();
        this.stageTimeout = stageTimeout != null ? stageTimeout : Duration.ofMinutes(15);
    }

    @Override
    public DeploymentDto createDeployment(CreateDeploymentCommand command) {
        return createOrReplayDeployment(command).deployment();
    }

    @Override
    public CreateDeploymentResult createOrReplayDeployment(CreateDeploymentCommand command) {
        String principal = (command.principalId() == null || command.principalId().isBlank())
                ? "anonymous" : command.principalId().trim();
        String env = (command.environment() == null || command.environment().isBlank())
                ? "production" : command.environment().trim();
        String fingerprint = computeFingerprint(command, env);

        return transactionPort.executeInTransaction(() -> {
            if (command.idempotencyKey() != null && !command.idempotencyKey().isBlank()) {
                Optional<IdempotencyPort.IdempotencyRecord> existingKey =
                        idempotencyPort.find(principal, command.projectId(), command.idempotencyKey().trim());
                if (existingKey.isPresent()) {
                    IdempotencyPort.IdempotencyRecord rec = existingKey.get();
                    if (!rec.requestFingerprint().equals(fingerprint)) {
                        throw new IllegalStateException("Idempotency-Key reused with a different request payload");
                    }
                    Deployment existing = deploymentRepository.findById(rec.deploymentId())
                            .orElseThrow(() -> new DeploymentNotFoundException(rec.deploymentId()));
                    return new CreateDeploymentResult(DeploymentDto.fromDomain(existing), false);
                }
            }

            Optional<UUID> activeRun = concurrencyGuard.lockAndFindActiveRun(command.projectId());
            if (activeRun.isPresent()) {
                throw new ConflictException(DeploymentMessageCode.DEPLOYMENT_ALREADY_IN_PROGRESS, activeRun.get());
            }

            Instant now = clock.instant();
            Deployment deployment = Deployment.create(
                    command.projectId(),
                    command.repositoryUrl(),
                    command.branch(),
                    command.commitHash(),
                    env,
                    Deployment.WORKFLOW_VERSION_V2,
                    principal,
                    now
            );

            DeploymentStage fetchStage = deployment.startSourceFetch(now, now.plus(stageTimeout));
            Deployment saved = deploymentRepository.save(deployment);

            Map<String, String> redactedEnvRefs = environmentVariablesPort.storeAndRedact(
                    saved.getId(), command.environmentVariables());

            if (command.idempotencyKey() != null && !command.idempotencyKey().isBlank()) {
                idempotencyPort.save(principal, command.projectId(), command.idempotencyKey().trim(),
                        fingerprint, saved.getId());
            }

            UUID fetchCommandId = UUID.randomUUID();
            SourceFetchRequestedEvent fetchCommand = new SourceFetchRequestedEvent(
                    fetchCommandId,
                    saved.getId(),
                    fetchStage.stageExecutionId(),
                    saved.getProjectId(),
                    saved.getRepositoryUrl(),
                    saved.getBranch(),
                    saved.getCommitHash(),
                    now
            );
            outboxPort.enqueue(
                    fetchCommandId,
                    saved.getId(),
                    fetchStage.stageExecutionId(),
                    KafkaTopics.SOURCE_EVENTS,
                    saved.getId().toString(),
                    "SourceFetchRequestedEvent",
                    fetchCommand
            );

            // Audit / Monitoring started event (with redacted env var refs only)
            eventPublisherPort.publishDeploymentStarted(saved, redactedEnvRefs);

            return new CreateDeploymentResult(DeploymentDto.fromDomain(saved), true);
        });
    }

    @Override
    public DeploymentDto getDeploymentById(UUID id) {
        return deploymentRepository.findById(id)
                .map(DeploymentDto::fromDomain)
                .orElseThrow(() -> new DeploymentNotFoundException(id));
    }

    @Override
    public List<DeploymentDto> getDeploymentsByProjectId(UUID projectId) {
        return deploymentRepository.findByProjectId(projectId)
                .stream()
                .map(DeploymentDto::fromDomain)
                .toList();
    }

    @Override
    public DeploymentDto cancelDeployment(UUID id) {
        return transactionPort.executeInTransaction(() -> {
            Deployment deployment = deploymentRepository.findById(id)
                    .orElseThrow(() -> new DeploymentNotFoundException(id));

            if (deployment.getStatus() == DeploymentStatus.CANCELLED) {
                return DeploymentDto.fromDomain(deployment);
            }

            if (deployment.getStatus() == DeploymentStatus.CANCEL_REQUESTED) {
                return DeploymentDto.fromDomain(deployment);
            }

            Instant now = clock.instant();
            if (deployment.getStatus() == DeploymentStatus.BUILDING && deployment.getBuildJobId() != null) {
                UUID stage = deployment.activeStage().orElseThrow().stageExecutionId();
                outboxPort.enqueue(UUID.randomUUID(), id, stage, KafkaTopics.BUILD_EVENTS, id.toString(),
                        "BuildCancelRequestedEvent", new com.source2deploy.event.build.BuildCancelRequestedEvent(
                                deployment.getBuildJobId(), id, stage));
                deployment.requestCancel(now);
                return DeploymentDto.fromDomain(deploymentRepository.save(deployment));
            }
            outboxPort.cancelPendingForDeployment(id);
            boolean dispatched = outboxPort.hasDispatchedCommand(id);

            if (!dispatched || deployment.getStatus() == DeploymentStatus.PENDING) {
                deployment.cancelImmediately("Cancelled before worker dispatch", now);
                Deployment saved = deploymentRepository.save(deployment);
                eventPublisherPort.publishDeploymentFailed(saved, "CANCELLED", "Cancelled by user");
                return DeploymentDto.fromDomain(saved);
            } else {
                deployment.requestCancel(now);
                Deployment saved = deploymentRepository.save(deployment);
                return DeploymentDto.fromDomain(saved);
            }
        });
    }

    private String computeFingerprint(CreateDeploymentCommand cmd, String env) {
        StringBuilder sb = new StringBuilder();
        sb.append(cmd.projectId()).append('|')
                .append(cmd.repositoryUrl() != null ? cmd.repositoryUrl().trim() : "").append('|')
                .append(cmd.branch() != null && !cmd.branch().isBlank() ? cmd.branch().trim() : "main").append('|')
                .append(cmd.commitHash() != null ? cmd.commitHash().trim() : "").append('|')
                .append(env).append('|');
        if (cmd.environmentVariables() != null && !cmd.environmentVariables().isEmpty()) {
            new TreeMap<>(cmd.environmentVariables()).forEach((k, v) -> sb.append(k).append('=').append(v).append(';'));
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
