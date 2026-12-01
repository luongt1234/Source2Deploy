package com.source2deploy.sourceservice.infrastructure.persistence.entity;

import com.source2deploy.sourceservice.domain.model.SourceProvider;
import com.source2deploy.sourceservice.domain.model.WebhookProcessingStatus;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * Bảng {@code source_webhook_deliveries}: Lưu vết các webhook gửi từ Git provider
 * nhằm kiểm tra chữ ký HMAC, audit lịch sử nhận webhook và chống xử lý trùng (idempotency).
 */
@Entity
@Table(name = "source_webhook_deliveries", indexes = {
        @Index(name = "idx_webhook_repo_id", columnList = "source_repository_id"),
        @Index(name = "idx_webhook_status", columnList = "processing_status")
}, uniqueConstraints = {
        @UniqueConstraint(name = "uq_webhook_delivery_id", columnNames = {"delivery_id"})
})
@Getter
@Setter
@NoArgsConstructor
public class SourceWebhookDeliveryJpaEntity {

    /** Khóa chính bản ghi webhook. */
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    /** Tham chiếu tới repository nguồn trong bảng source_repositories (nullable nếu chưa map được). */
    @Column(name = "source_repository_id")
    private UUID sourceRepositoryId;

    /** Mã delivery duy nhất từ header webhook (VD: X-GitHub-Delivery) để chống xử lý lặp khi provider retry. */
    @Column(name = "delivery_id", nullable = false, length = 128)
    private String deliveryId;

    /** Nhà cung cấp gửi webhook (GITHUB, GITLAB, BITBUCKET). */
    @Enumerated(EnumType.STRING)
    @Column(name = "provider", nullable = false, length = 30)
    private SourceProvider provider;

    /** Tên sự kiện Git nhận được (VD: push, pull_request, ping). */
    @Column(name = "event_type", nullable = false, length = 64)
    private String eventType;

    /** Nhánh Git được trích xuất từ payload webhook. */
    @Column(name = "ref_branch", length = 100)
    private String refBranch;

    /** Commit SHA được đẩy lên trong sự kiện push. */
    @Column(name = "commit_hash", length = 64)
    private String commitHash;

    /** Kết quả kiểm tra chữ ký HMAC (true nếu hợp lệ). */
    @Column(name = "signature_valid", nullable = false)
    private boolean signatureValid;

    /** Trạng thái xử lý webhook (RECEIVED, PROCESSED, IGNORED, FAILED). */
    @Enumerated(EnumType.STRING)
    @Column(name = "processing_status", nullable = false, length = 30)
    private WebhookProcessingStatus processingStatus;

    /** ID của SourceSnapshot được kích hoạt từ webhook này (nullable nếu IGNORED hoặc FAILED). */
    @Column(name = "snapshot_id")
    private UUID snapshotId;

    /** Nội dung payload tóm tắt dạng JSON phục vụ kiểm tra/audit. */
    @Column(name = "payload_summary", columnDefinition = "TEXT")
    private String payloadSummary;

    /** Lý do bỏ qua hoặc thông điệp lỗi khi xử lý webhook. */
    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    /** Thời điểm tiếp nhận webhook. */
    @Column(name = "received_at", nullable = false, updatable = false)
    private Instant receivedAt;

    public SourceWebhookDeliveryJpaEntity(UUID id,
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
        this.id = id;
        this.sourceRepositoryId = sourceRepositoryId;
        this.deliveryId = deliveryId;
        this.provider = provider;
        this.eventType = eventType;
        this.refBranch = refBranch;
        this.commitHash = commitHash;
        this.signatureValid = signatureValid;
        this.processingStatus = processingStatus;
        this.snapshotId = snapshotId;
        this.payloadSummary = payloadSummary;
        this.errorMessage = errorMessage;
        this.receivedAt = receivedAt;
    }
}
