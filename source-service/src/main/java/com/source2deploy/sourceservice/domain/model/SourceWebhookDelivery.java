package com.source2deploy.sourceservice.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure Java Domain Entity (Aggregate Root) - Lưu vết sự kiện webhook nhận từ Git provider
 * để đảm bảo kiểm tra chữ ký và xử lý idempotent (tránh kích hoạt clone/deploy trùng).
 */
public class SourceWebhookDelivery {

    /** Khóa chính bản ghi webhook delivery. */
    private final UUID id;

    /** ID repository nguồn tương ứng trong bảng source_repositories (nullable nếu chưa map được). */
    private final UUID sourceRepositoryId;

    /** ID delivery duy nhất do Git provider gửi trong header (VD: X-GitHub-Delivery). */
    private final String deliveryId;

    /** Nhà cung cấp gửi webhook (GITHUB, GITLAB, BITBUCKET). */
    private final SourceProvider provider;

    /** Loại sự kiện Git (VD: push, pull_request, ping). */
    private final String eventType;

    /** Tên nhánh nhận được từ payload webhook (VD: main). */
    private final String refBranch;

    /** Commit SHA được đẩy lên trong sự kiện push. */
    private final String commitHash;

    /** Kết quả xác thực chữ ký HMAC (X-Hub-Signature-256). */
    private final boolean signatureValid;

    /** Trạng thái xử lý webhook (RECEIVED, PROCESSED, IGNORED, FAILED). */
    private WebhookProcessingStatus processingStatus;

    /** ID của SourceSnapshot được sinh ra từ webhook này (nullable nếu IGNORED/FAILED). */
    private UUID snapshotId;

    /** Bản tóm tắt payload JSON phục vụ audit/debug. */
    private final String payloadSummary;

    /** Thông điệp lỗi hoặc lý do bỏ qua webhook. */
    private String errorMessage;

    /** Thời điểm hệ thống tiếp nhận webhook. */
    private final Instant receivedAt;

    public SourceWebhookDelivery(UUID id,
                                 UUID sourceRepositoryId,
                                 String deliveryId,
                                 SourceProvider provider,
                                 String eventType,
                                 String refBranch,
                                 String commitHash,
                                 boolean signatureValid,
                                 WebhookProcessingStatus processingStatus,
                                 UUID snapshotId,
                                 String payloadSummary,
                                 String errorMessage,
                                 Instant receivedAt) {
        this.id = Objects.requireNonNull(id, "Webhook ID must not be null");
        this.sourceRepositoryId = sourceRepositoryId;
        this.deliveryId = Objects.requireNonNull(deliveryId, "Delivery ID must not be null");
        this.provider = provider != null ? provider : SourceProvider.GITHUB;
        this.eventType = Objects.requireNonNull(eventType, "Event type must not be null");
        this.refBranch = refBranch;
        this.commitHash = commitHash;
        this.signatureValid = signatureValid;
        this.processingStatus = processingStatus != null ? processingStatus : WebhookProcessingStatus.RECEIVED;
        this.snapshotId = snapshotId;
        this.payloadSummary = payloadSummary;
        this.errorMessage = errorMessage;
        this.receivedAt = receivedAt != null ? receivedAt : Instant.now();
    }

    public void markProcessed(UUID snapshotId) {
        this.processingStatus = WebhookProcessingStatus.PROCESSED;
        this.snapshotId = snapshotId;
        this.errorMessage = null;
    }

    public void markIgnored(String reason) {
        this.processingStatus = WebhookProcessingStatus.IGNORED;
        this.errorMessage = reason;
    }

    public void markFailed(String errorMessage) {
        this.processingStatus = WebhookProcessingStatus.FAILED;
        this.errorMessage = errorMessage;
    }

    public UUID getId() { return id; }
    public UUID getSourceRepositoryId() { return sourceRepositoryId; }
    public String getDeliveryId() { return deliveryId; }
    public SourceProvider getProvider() { return provider; }
    public String getEventType() { return eventType; }
    public String getRefBranch() { return refBranch; }
    public String getCommitHash() { return commitHash; }
    public boolean isSignatureValid() { return signatureValid; }
    public WebhookProcessingStatus getProcessingStatus() { return processingStatus; }
    public UUID getSnapshotId() { return snapshotId; }
    public String getPayloadSummary() { return payloadSummary; }
    public String getErrorMessage() { return errorMessage; }
    public Instant getReceivedAt() { return receivedAt; }
}
