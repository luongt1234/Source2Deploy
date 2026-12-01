package com.source2deploy.sourceservice.application.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.sourceservice.application.command.FetchSourceCommand;
import com.source2deploy.sourceservice.application.dto.SourceDto;
import com.source2deploy.sourceservice.application.port.input.FetchSourceUseCase;
import com.source2deploy.sourceservice.application.port.input.HandleGitHubWebhookUseCase;
import com.source2deploy.sourceservice.domain.model.SourceProvider;
import com.source2deploy.sourceservice.domain.model.SourceRepo;
import com.source2deploy.sourceservice.domain.model.SourceWebhookDelivery;
import com.source2deploy.sourceservice.domain.model.WebhookProcessingStatus;
import com.source2deploy.sourceservice.domain.repository.SourceRepoRepository;
import com.source2deploy.sourceservice.domain.repository.SourceWebhookDeliveryRepository;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * Xử lý webhook từ GitHub: kiểm tra trùng lặp (delivery_id), xác thực chữ ký HMAC-SHA256
 * và kích hoạt fetch snapshot khi có push vào nhánh cấu hình auto-sync.
 */
public class GitHubWebhookService implements HandleGitHubWebhookUseCase {

    private final SourceWebhookDeliveryRepository deliveryRepository;
    private final SourceRepoRepository sourceRepoRepository;
    private final FetchSourceUseCase fetchSourceUseCase;
    private final ObjectMapper objectMapper;
    private final String webhookSecret;

    public GitHubWebhookService(SourceWebhookDeliveryRepository deliveryRepository,
                                SourceRepoRepository sourceRepoRepository,
                                FetchSourceUseCase fetchSourceUseCase,
                                ObjectMapper objectMapper,
                                String webhookSecret) {
        this.deliveryRepository = deliveryRepository;
        this.sourceRepoRepository = sourceRepoRepository;
        this.fetchSourceUseCase = fetchSourceUseCase;
        this.objectMapper = objectMapper;
        this.webhookSecret = webhookSecret;
    }

    @Override
    public WebhookHandleResult handleGitHubWebhook(String deliveryId,
                                                     String eventType,
                                                     String signature256,
                                                     String rawPayload) {
        if (deliveryId == null || deliveryId.isBlank()) {
            return new WebhookHandleResult(false, false, false, "FAILED", "Missing X-GitHub-Delivery header");
        }

        if (deliveryRepository.findByDeliveryId(deliveryId).isPresent()) {
            return new WebhookHandleResult(true, true, true, "DUPLICATE", "Webhook delivery already processed");
        }

        boolean signatureValid = verifySignature(rawPayload, signature256);
        String event = (eventType == null || eventType.isBlank()) ? "unknown" : eventType;

        String repoUrl = null;
        String refBranch = null;
        String commitHash = null;

        try {
            JsonNode root = objectMapper.readTree(rawPayload != null ? rawPayload : "{}");
            if (root.has("repository") && root.get("repository").has("clone_url")) {
                repoUrl = root.get("repository").get("clone_url").asText();
            } else if (root.has("repository") && root.get("repository").has("html_url")) {
                repoUrl = root.get("repository").get("html_url").asText();
            }
            if (root.has("ref")) {
                String ref = root.get("ref").asText();
                refBranch = ref.startsWith("refs/heads/") ? ref.substring("refs/heads/".length()) : ref;
            }
            if (root.has("after")) {
                commitHash = root.get("after").asText();
            }
        } catch (Exception ex) {
            SourceWebhookDelivery failed = new SourceWebhookDelivery(
                    UUID.randomUUID(), null, deliveryId, SourceProvider.GITHUB, event,
                    null, null, signatureValid, WebhookProcessingStatus.FAILED,
                    null, truncate(rawPayload, 1000), "Invalid JSON payload: " + ex.getMessage(), Instant.now());
            deliveryRepository.save(failed);
            return new WebhookHandleResult(false, false, signatureValid, "FAILED", "Invalid JSON payload");
        }

        Optional<SourceRepo> repoOpt = repoUrl != null
                ? sourceRepoRepository.findByRepositoryUrl(repoUrl)
                : Optional.empty();
        UUID repoId = repoOpt.map(SourceRepo::getId).orElse(null);

        if (!signatureValid) {
            SourceWebhookDelivery failed = new SourceWebhookDelivery(
                    UUID.randomUUID(), repoId, deliveryId, SourceProvider.GITHUB, event,
                    refBranch, commitHash, false, WebhookProcessingStatus.FAILED,
                    null, truncate(rawPayload, 1000), "Invalid HMAC signature", Instant.now());
            deliveryRepository.save(failed);
            return new WebhookHandleResult(false, false, false, "UNAUTHORIZED", "Invalid webhook signature");
        }

        if (!"push".equalsIgnoreCase(event) || repoOpt.isEmpty()) {
            String reason = !"push".equalsIgnoreCase(event)
                    ? "Ignored event type: " + event
                    : "Repository not registered: " + repoUrl;
            SourceWebhookDelivery ignored = new SourceWebhookDelivery(
                    UUID.randomUUID(), repoId, deliveryId, SourceProvider.GITHUB, event,
                    refBranch, commitHash, true, WebhookProcessingStatus.IGNORED,
                    null, truncate(rawPayload, 1000), reason, Instant.now());
            deliveryRepository.save(ignored);
            return new WebhookHandleResult(true, false, true, "IGNORED", reason);
        }

        SourceRepo repo = repoOpt.get();
        if (!repo.isAutoSyncEnabled() || (refBranch != null && !refBranch.equals(repo.getDefaultBranch()))) {
            String reason = !repo.isAutoSyncEnabled()
                    ? "Auto-sync disabled for repository"
                    : "Push branch '" + refBranch + "' does not match default branch '" + repo.getDefaultBranch() + "'";
            SourceWebhookDelivery ignored = new SourceWebhookDelivery(
                    UUID.randomUUID(), repo.getId(), deliveryId, SourceProvider.GITHUB, event,
                    refBranch, commitHash, true, WebhookProcessingStatus.IGNORED,
                    null, truncate(rawPayload, 1000), reason, Instant.now());
            deliveryRepository.save(ignored);
            return new WebhookHandleResult(true, false, true, "IGNORED", reason);
        }

        FetchSourceCommand command = new FetchSourceCommand(
                repo.getProjectId(),
                null,
                UUID.randomUUID(),
                repo.getProvider(),
                repo.getRepositoryUrl(),
                refBranch,
                commitHash,
                repo.getGithubConnectionId()
        );
        SourceDto snapshot = fetchSourceUseCase.initiateFetchAsync(command);

        SourceWebhookDelivery processed = new SourceWebhookDelivery(
                UUID.randomUUID(), repo.getId(), deliveryId, SourceProvider.GITHUB, event,
                refBranch, commitHash, true, WebhookProcessingStatus.PROCESSED,
                snapshot.id(), truncate(rawPayload, 1000), null, Instant.now());
        deliveryRepository.save(processed);

        return new WebhookHandleResult(true, false, true, "PROCESSED", "Triggered snapshot " + snapshot.id());
    }

    private boolean verifySignature(String payload, String signature256) {
        if (webhookSecret == null || webhookSecret.isBlank()) {
            return false;
        }
        if (signature256 == null || !signature256.startsWith("sha256=")) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(webhookSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] expected = mac.doFinal((payload != null ? payload : "").getBytes(StandardCharsets.UTF_8));
            String expectedHeader = "sha256=" + HexFormat.of().formatHex(expected);
            return MessageDigest.isEqual(
                    expectedHeader.getBytes(StandardCharsets.UTF_8),
                    signature256.getBytes(StandardCharsets.UTF_8)
            );
        } catch (Exception ex) {
            return false;
        }
    }

    private String truncate(String value, int maxLen) {
        if (value == null || value.length() <= maxLen) {
            return value;
        }
        return value.substring(0, maxLen);
    }
}
