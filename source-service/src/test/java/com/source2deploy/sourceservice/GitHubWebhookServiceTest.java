package com.source2deploy.sourceservice;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.sourceservice.application.dto.SourceDto;
import com.source2deploy.sourceservice.application.port.input.FetchSourceUseCase;
import com.source2deploy.sourceservice.application.port.input.HandleGitHubWebhookUseCase;
import com.source2deploy.sourceservice.application.service.GitHubWebhookService;
import com.source2deploy.sourceservice.domain.model.SourceProvider;
import com.source2deploy.sourceservice.domain.model.SourceRepo;
import com.source2deploy.sourceservice.domain.model.SourceStatus;
import com.source2deploy.sourceservice.domain.model.SourceWebhookDelivery;
import com.source2deploy.sourceservice.domain.model.StorageType;
import com.source2deploy.sourceservice.domain.model.WebhookProcessingStatus;
import com.source2deploy.sourceservice.domain.repository.SourceRepoRepository;
import com.source2deploy.sourceservice.domain.repository.SourceWebhookDeliveryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class GitHubWebhookServiceTest {

    private static final String SECRET = "super-secret-webhook-key";

    @Mock
    private SourceWebhookDeliveryRepository deliveryRepository;
    @Mock
    private SourceRepoRepository sourceRepoRepository;
    @Mock
    private FetchSourceUseCase fetchSourceUseCase;

    private GitHubWebhookService webhookService;

    @BeforeEach
    void setUp() {
        webhookService = new GitHubWebhookService(
                deliveryRepository,
                sourceRepoRepository,
                fetchSourceUseCase,
                new ObjectMapper(),
                SECRET
        );
    }

    @Test
    void shouldRejectInvalidSignature() {
        when(deliveryRepository.findByDeliveryId("del-1")).thenReturn(Optional.empty());
        when(sourceRepoRepository.findByRepositoryUrl(any())).thenReturn(Optional.empty());
        when(deliveryRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        String payload = "{\"ref\":\"refs/heads/main\",\"after\":\"abc123\",\"repository\":{\"clone_url\":\"https://github.com/org/repo.git\"}}";

        HandleGitHubWebhookUseCase.WebhookHandleResult result = webhookService.handleGitHubWebhook(
                "del-1", "push", "sha256=invalid", payload
        );

        assertFalse(result.accepted());
        assertFalse(result.signatureValid());
        assertEquals("UNAUTHORIZED", result.status());
        verifyNoInteractions(fetchSourceUseCase);
    }

    @Test
    void shouldDeduplicateExistingDelivery() {
        SourceWebhookDelivery existing = new SourceWebhookDelivery(
                UUID.randomUUID(), UUID.randomUUID(), "del-dup", SourceProvider.GITHUB,
                "push", "main", "abc", true, WebhookProcessingStatus.PROCESSED,
                UUID.randomUUID(), "{}", null, Instant.now()
        );
        when(deliveryRepository.findByDeliveryId("del-dup")).thenReturn(Optional.of(existing));

        HandleGitHubWebhookUseCase.WebhookHandleResult result = webhookService.handleGitHubWebhook(
                "del-dup", "push", "sha256=anything", "{}"
        );

        assertTrue(result.accepted());
        assertTrue(result.duplicate());
        assertEquals("DUPLICATE", result.status());
        verifyNoInteractions(fetchSourceUseCase);
    }

    @Test
    void shouldTriggerAsyncFetchOnValidPushToAutoSyncRepo() throws Exception {
        UUID projectId = UUID.randomUUID();
        UUID snapshotId = UUID.randomUUID();
        String repoUrl = "https://github.com/org/repo.git";
        SourceRepo repo = SourceRepo.register(projectId, SourceProvider.GITHUB, repoUrl, "main", null, true);

        String payload = "{\"ref\":\"refs/heads/main\",\"after\":\"abc123\",\"repository\":{\"clone_url\":\"" + repoUrl + "\"}}";
        String sig = sign(payload);

        when(deliveryRepository.findByDeliveryId("del-2")).thenReturn(Optional.empty());
        when(sourceRepoRepository.findByRepositoryUrl(repoUrl)).thenReturn(Optional.of(repo));
        when(deliveryRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(fetchSourceUseCase.initiateFetchAsync(any())).thenReturn(new SourceDto(
                snapshotId, repo.getId(), projectId, null, SourceProvider.GITHUB,
                repoUrl, "main", "abc123", SourceStatus.PENDING, StorageType.LOCAL,
                null, null, null, null, null, null, List.of(), Instant.now(), Instant.now()
        ));

        HandleGitHubWebhookUseCase.WebhookHandleResult result = webhookService.handleGitHubWebhook(
                "del-2", "push", sig, payload
        );

        assertTrue(result.accepted());
        assertTrue(result.signatureValid());
        assertEquals("PROCESSED", result.status());
        verify(fetchSourceUseCase).initiateFetchAsync(any());
    }

    private String sign(String payload) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        byte[] bytes = mac.doFinal(payload.getBytes(StandardCharsets.UTF_8));
        return "sha256=" + HexFormat.of().formatHex(bytes);
    }
}
