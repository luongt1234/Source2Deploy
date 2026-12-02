package com.source2deploy.sourceservice;

import com.source2deploy.sourceservice.application.command.FetchSourceCommand;
import com.source2deploy.sourceservice.application.dto.SourceDto;
import com.source2deploy.sourceservice.application.port.output.ArtifactStoragePort;
import com.source2deploy.sourceservice.application.port.output.GitCredentialPort;
import com.source2deploy.sourceservice.application.port.output.GitFetchPort;
import com.source2deploy.sourceservice.application.port.output.SourceEventPublisherPort;
import com.source2deploy.sourceservice.application.port.output.TransactionPort;
import com.source2deploy.sourceservice.application.service.SourceApplicationService;
import com.source2deploy.sourceservice.domain.model.SourceProvider;
import com.source2deploy.sourceservice.domain.model.SourceRepo;
import com.source2deploy.sourceservice.domain.model.SourceSnapshot;
import com.source2deploy.sourceservice.domain.model.SourceStatus;
import com.source2deploy.sourceservice.domain.model.StorageType;
import com.source2deploy.sourceservice.domain.repository.SourceRepoRepository;
import com.source2deploy.sourceservice.domain.repository.SourceRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executor;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class SourceApplicationServiceTest {

    @Mock
    private SourceRepository sourceRepository;
    @Mock
    private SourceRepoRepository sourceRepoRepository;
    @Mock
    private SourceEventPublisherPort eventPublisherPort;
    @Mock
    private GitFetchPort gitFetchPort;
    @Mock
    private GitCredentialPort gitCredentialPort;
    @Mock
    private ArtifactStoragePort artifactStoragePort;

    private SourceApplicationService service;

    @BeforeEach
    void setUp() {
        Executor directExecutor = Runnable::run;
        TransactionPort directTx = new TransactionPort() {
            @Override
            public <T> T executeInTransaction(java.util.function.Supplier<T> action) {
                return action.get();
            }
        };
        service = new SourceApplicationService(
                sourceRepository,
                sourceRepoRepository,
                eventPublisherPort,
                gitFetchPort,
                gitCredentialPort,
                artifactStoragePort,
                directTx,
                directExecutor,
                Duration.ofHours(24)
        );
    }

    @Test
    void fetchSourceShouldClonePackUploadAndPublishReadyEvent() {
        UUID projectId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();
        FetchSourceCommand command = new FetchSourceCommand(
                projectId,
                deploymentId,
                UUID.randomUUID(),
                SourceProvider.GITHUB,
                "https://github.com/myorg/myservice.git",
                "main",
                null,
                null
        );

        when(sourceRepository.findByDeploymentId(deploymentId)).thenReturn(Optional.empty());
        when(sourceRepoRepository.findByProjectId(projectId)).thenReturn(Optional.empty());
        when(sourceRepoRepository.save(any(SourceRepo.class))).thenAnswer(inv -> inv.getArgument(0));
        when(sourceRepoRepository.findById(any(UUID.class))).thenReturn(Optional.empty());
        when(sourceRepository.save(any(SourceSnapshot.class))).thenAnswer(inv -> inv.getArgument(0));
        when(gitCredentialPort.resolveAccessToken(null)).thenReturn(Optional.empty());
        when(gitFetchPort.fetchRepository(any(), any(), any(), any(), any())).thenReturn("deadbeef1234");
        when(artifactStoragePort.storeArchive(eq(projectId), any(UUID.class), any()))
                .thenReturn(new ArtifactStoragePort.StoredArtifact(
                        StorageType.S3,
                        "s3://source2deploy-artifacts/projects/" + projectId + "/sources/snap.tar.gz",
                        "sha256hex",
                        2048L
                ));

        SourceDto result = service.fetchSource(command);

        assertEquals(SourceStatus.READY, result.status());
        assertEquals("deadbeef1234", result.commitHash());
        assertEquals(StorageType.S3, result.storageType());
        assertEquals("sha256hex", result.archiveChecksum());
        assertEquals(2048L, result.sizeBytes());
        assertEquals(4, result.steps().size());
        verify(eventPublisherPort).publishSourceReady(any(SourceSnapshot.class));
        verify(eventPublisherPort, never()).publishSourceFailed(any());
    }

    @Test
    void fetchSourceShouldMarkFailedAndPublishFailedEventWhenGitFails() {
        UUID projectId = UUID.randomUUID();
        FetchSourceCommand command = new FetchSourceCommand(
                projectId,
                "https://github.com/myorg/private-repo.git",
                "main",
                null
        );

        when(sourceRepoRepository.findByProjectId(projectId)).thenReturn(Optional.empty());
        when(sourceRepoRepository.save(any(SourceRepo.class))).thenAnswer(inv -> inv.getArgument(0));
        when(sourceRepository.save(any(SourceSnapshot.class))).thenAnswer(inv -> inv.getArgument(0));
        when(gitCredentialPort.resolveAccessToken(null)).thenReturn(Optional.empty());
        when(gitFetchPort.fetchRepository(any(), any(), any(), any(), any()))
                .thenThrow(new IllegalStateException("Authentication failed"));

        SourceDto result = service.fetchSource(command);

        assertEquals(SourceStatus.FAILED, result.status());
        assertEquals("Authentication failed", result.errorMessage());
        verify(eventPublisherPort).publishSourceFailed(any(SourceSnapshot.class));
        verify(eventPublisherPort, never()).publishSourceReady(any());
    }
}
