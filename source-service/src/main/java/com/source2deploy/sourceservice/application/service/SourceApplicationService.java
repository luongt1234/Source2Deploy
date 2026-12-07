package com.source2deploy.sourceservice.application.service;

import com.source2deploy.sourceservice.application.command.FetchSourceCommand;
import com.source2deploy.sourceservice.application.dto.SourceDto;
import com.source2deploy.sourceservice.application.port.input.FetchSourceUseCase;
import com.source2deploy.sourceservice.application.port.input.GetSourceUseCase;
import com.source2deploy.sourceservice.application.port.output.ArtifactStoragePort;
import com.source2deploy.sourceservice.application.port.output.GitCredentialPort;
import com.source2deploy.sourceservice.application.port.output.GitFetchPort;
import com.source2deploy.sourceservice.application.port.output.SourceEventPublisherPort;
import com.source2deploy.sourceservice.application.port.output.TransactionPort;
import com.source2deploy.sourceservice.domain.exception.SourceNotFoundException;
import com.source2deploy.sourceservice.domain.model.FetchStepName;
import com.source2deploy.sourceservice.domain.model.SourceFetchStep;
import com.source2deploy.sourceservice.domain.model.SourceProvider;
import com.source2deploy.sourceservice.domain.model.SourceRepo;
import com.source2deploy.sourceservice.domain.model.SourceSnapshot;
import com.source2deploy.sourceservice.domain.model.SourceStatus;
import com.source2deploy.sourceservice.domain.repository.SourceRepoRepository;
import com.source2deploy.sourceservice.domain.repository.SourceRepository;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.stream.Stream;

/**
 * Pure Application Service - Điều phối quy trình nhận mã nguồn, lưu snapshot và phát sự kiện.
 * Không phụ thuộc Spring Framework.
 */
public class SourceApplicationService implements FetchSourceUseCase, GetSourceUseCase {

    private final SourceRepository sourceRepository;
    private final SourceRepoRepository sourceRepoRepository;
    private final SourceEventPublisherPort eventPublisherPort;
    private final GitFetchPort gitFetchPort;
    private final GitCredentialPort gitCredentialPort;
    private final ArtifactStoragePort artifactStoragePort;
    private final TransactionPort transactionPort;
    private final Executor asyncExecutor;
    private final Duration artifactTtl;

    public SourceApplicationService(SourceRepository sourceRepository,
                                    SourceRepoRepository sourceRepoRepository,
                                    SourceEventPublisherPort eventPublisherPort,
                                    GitFetchPort gitFetchPort,
                                    GitCredentialPort gitCredentialPort,
                                    ArtifactStoragePort artifactStoragePort,
                                    TransactionPort transactionPort,
                                    Executor asyncExecutor,
                                    Duration artifactTtl) {
        this.sourceRepository = sourceRepository;
        this.sourceRepoRepository = sourceRepoRepository;
        this.eventPublisherPort = eventPublisherPort;
        this.gitFetchPort = gitFetchPort;
        this.gitCredentialPort = gitCredentialPort;
        this.artifactStoragePort = artifactStoragePort;
        this.transactionPort = transactionPort;
        this.asyncExecutor = asyncExecutor;
        this.artifactTtl = artifactTtl != null ? artifactTtl : Duration.ofHours(24);
    }

    @Override
    public SourceDto fetchSource(FetchSourceCommand command) {
        if (command.deploymentId() != null) {
            Optional<SourceSnapshot> existing = sourceRepository.findByDeploymentId(command.deploymentId());
            if (existing.isPresent()) {
                return SourceDto.fromDomain(existing.get());
            }
        }
        SourceSnapshot snapshot = createInitialSnapshot(UUID.randomUUID(), command);
        SourceSnapshot saved = sourceRepository.save(snapshot);
        SourceSnapshot completed = executeFetch(saved, null);
        return SourceDto.fromDomain(completed);
    }

    @Override
    public SourceDto initiateFetchAsync(FetchSourceCommand command) {
        if (command.deploymentId() != null) {
            Optional<SourceSnapshot> existing = sourceRepository.findByDeploymentId(command.deploymentId());
            if (existing.isPresent()) {
                return SourceDto.fromDomain(existing.get());
            }
        }
        SourceSnapshot snapshot = createInitialSnapshot(UUID.randomUUID(), command);
        SourceSnapshot saved = sourceRepository.save(snapshot);
        CompletableFuture.runAsync(() -> executeFetch(saved, null), asyncExecutor);
        return SourceDto.fromDomain(saved);
    }

    public SourceDto fetchForDeployment(UUID commandId,
                                        UUID deploymentId,
                                        UUID stageExecutionId,
                                        UUID projectId,
                                        String repositoryUrl,
                                        String branch,
                                        String commitHash) {
        UUID snapshotId = commandId != null ? commandId : UUID.randomUUID();
        Optional<SourceSnapshot> existing = sourceRepository.findById(snapshotId);
        if (existing.isPresent()) {
            SourceSnapshot committed = existing.get();
            transactionPort.executeInTransaction(() -> {
                if (committed.getStatus() == SourceStatus.FAILED) {
                    eventPublisherPort.publishSourceFailed(committed, deploymentId, stageExecutionId, "SOURCE_FETCH_FAILED");
                } else {
                    eventPublisherPort.publishSourceReady(committed, deploymentId, stageExecutionId);
                }
            });
            return SourceDto.fromDomain(committed);
        }

        FetchSourceCommand command = new FetchSourceCommand(
                projectId, deploymentId, deploymentId, SourceProvider.GITHUB,
                repositoryUrl, branch, commitHash, null
        );
        SourceSnapshot snapshot = createInitialSnapshot(snapshotId, command);
        SourceSnapshot saved = sourceRepository.save(snapshot);
        SourceSnapshot completed = executeFetch(saved, stageExecutionId);
        return SourceDto.fromDomain(completed);
    }

    public SourceSnapshot executeFetch(SourceSnapshot snapshot, UUID stageExecutionId) {
        Path tempDir = null;
        SourceFetchStep currentStep = null;
        try {
            snapshot.startFetching();

            currentStep = SourceFetchStep.start(snapshot.getId(), FetchStepName.VALIDATE_URL);
            snapshot.addStep(currentStep);
            currentStep.succeed("Validated repository URL: " + snapshot.getRepositoryUrl());

            currentStep = SourceFetchStep.start(snapshot.getId(), FetchStepName.RESOLVE_CREDENTIAL);
            snapshot.addStep(currentStep);
            Optional<String> token = gitCredentialPort.resolveAccessToken(snapshot.getGithubConnectionId());
            if (token.isPresent()) {
                currentStep.succeed("Resolved Git access credential");
            } else {
                currentStep.skip("No private credential required or configured");
            }

            currentStep = SourceFetchStep.start(snapshot.getId(), FetchStepName.GIT_CLONE);
            snapshot.addStep(currentStep);
            tempDir = Files.createTempDirectory("s2d-src-" + snapshot.getId() + "-");
            Path repoDir = tempDir.resolve("repo");
            String resolvedCommit = gitFetchPort.fetchRepository(
                    snapshot.getRepositoryUrl(),
                    snapshot.getBranch(),
                    snapshot.getCommitHash(),
                    token.orElse(null),
                    repoDir
            );
            currentStep.succeed("Fetched repository at commit " + resolvedCommit);

            currentStep = SourceFetchStep.start(snapshot.getId(), FetchStepName.PACK_ARCHIVE);
            snapshot.addStep(currentStep);
            ArtifactStoragePort.StoredArtifact stored = artifactStoragePort.storeArchive(
                    snapshot.getProjectId(),
                    snapshot.getId(),
                    repoDir
            );
            currentStep.succeed("Packed and uploaded archive (" + stored.sizeBytes() + " bytes)");

            Instant expiresAt = Instant.now().plus(artifactTtl);
            snapshot.markReady(
                    resolvedCommit,
                    stored.storageType(),
                    stored.storagePath(),
                    stored.archiveChecksum(),
                    stored.sizeBytes(),
                    expiresAt
            );

            return transactionPort.executeInTransaction(() -> {
                SourceSnapshot saved = sourceRepository.save(snapshot);
                updateSourceRepoSync(saved, resolvedCommit);
                if (stageExecutionId != null) {
                    eventPublisherPort.publishSourceReady(saved, saved.getDeploymentId(), stageExecutionId);
                } else {
                    eventPublisherPort.publishSourceReady(saved);
                }
                return saved;
            });
        } catch (Exception ex) {
            if (currentStep != null) {
                currentStep.fail(ex.getMessage());
            }
            snapshot.markFailed(ex.getMessage());
            return transactionPort.executeInTransaction(() -> {
                SourceSnapshot failed = sourceRepository.save(snapshot);
                if (stageExecutionId != null) {
                    eventPublisherPort.publishSourceFailed(failed, failed.getDeploymentId(), stageExecutionId, "SOURCE_FETCH_FAILED");
                } else {
                    eventPublisherPort.publishSourceFailed(failed);
                }
                return failed;
            });
        } finally {
            deleteDirectoryQuietly(tempDir);
        }
    }

    @Override
    public SourceDto getSourceById(UUID id) {
        return sourceRepository.findById(id)
                .map(SourceDto::fromDomain)
                .orElseThrow(() -> new SourceNotFoundException(id));
    }

    @Override
    public List<SourceDto> getSourcesByProjectId(UUID projectId) {
        return sourceRepository.findByProjectId(projectId)
                .stream()
                .map(SourceDto::fromDomain)
                .toList();
    }

    private SourceSnapshot createInitialSnapshot(UUID snapshotId, FetchSourceCommand command) {
        SourceProvider provider = command.provider() != null ? command.provider() : SourceProvider.GITHUB;
        SourceRepo repo = sourceRepoRepository.findByProjectId(command.projectId())
                .orElseGet(() -> sourceRepoRepository.save(SourceRepo.register(
                        command.projectId(),
                        provider,
                        command.repositoryUrl(),
                        command.branch(),
                        command.githubConnectionId(),
                        false
                )));

        UUID connectionId = command.githubConnectionId() != null
                ? command.githubConnectionId()
                : repo.getGithubConnectionId();

        return SourceSnapshot.createWithId(
                snapshotId,
                repo.getId(),
                command.projectId(),
                command.deploymentId(),
                command.correlationId(),
                provider,
                command.repositoryUrl(),
                command.branch(),
                command.commitHash(),
                connectionId
        );
    }

    private void updateSourceRepoSync(SourceSnapshot snapshot, String resolvedCommit) {
        if (snapshot.getSourceRepositoryId() == null) {
            return;
        }
        sourceRepoRepository.findById(snapshot.getSourceRepositoryId()).ifPresent(repo -> {
            repo.recordSync(resolvedCommit, repo.getMirrorPath());
            sourceRepoRepository.save(repo);
        });
    }

    private void deleteDirectoryQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder())
                    .forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException ignored) {
                            // Best-effort cleanup
                        }
                    });
        } catch (IOException ignored) {
            // Best-effort cleanup
        }
    }
}
