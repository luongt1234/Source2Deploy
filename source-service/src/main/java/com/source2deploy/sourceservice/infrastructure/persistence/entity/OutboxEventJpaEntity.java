package com.source2deploy.sourceservice.infrastructure.persistence.entity;

import com.source2deploy.sourceservice.domain.model.OutboxStatus;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

/**
 * Bảng {@code outbox_events}: Áp dụng Transactional Outbox Pattern để lưu sự kiện Kafka
 * trong cùng transaction với dữ liệu nghiệp vụ, tránh mất event khi Kafka gặp sự cố tạm thời.
 */
@Entity
@Table(name = "outbox_events", indexes = {
        @Index(name = "idx_outbox_status_created_at", columnList = "status, created_at"),
        @Index(name = "idx_outbox_aggregate_id", columnList = "aggregate_id")
})
@Getter
@Setter
@NoArgsConstructor
public class OutboxEventJpaEntity {

    /** Khóa chính bản ghi outbox (cũng là eventId khi publish ra Kafka). */
    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    /** Tên loại aggregate phát sinh sự kiện (VD: SourceSnapshot). */
    @Column(name = "aggregate_type", nullable = false, length = 100)
    private String aggregateType;

    /** ID của aggregate phát sinh sự kiện (VD: sources.id). */
    @Column(name = "aggregate_id", nullable = false)
    private UUID aggregateId;

    /** Tên loại sự kiện (VD: SourceFetchedEvent, SourceFetchFailedEvent). */
    @Column(name = "event_type", nullable = false, length = 100)
    private String eventType;

    /** Tên Kafka topic đích (VD: source.events). */
    @Column(name = "topic", nullable = false, length = 100)
    private String topic;

    /** Nội dung sự kiện đã serialize dạng JSON. */
    @Column(name = "payload", nullable = false, columnDefinition = "TEXT")
    private String payload;

    /** Trạng thái gửi sự kiện (PENDING, PUBLISHED, FAILED). */
    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 30)
    private OutboxStatus status;

    /** Số lần worker đã thử gửi lại sự kiện lên Kafka. */
    @Column(name = "retry_count", nullable = false)
    private int retryCount;

    /** Thời điểm tạo bản ghi outbox. */
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    /** Thời điểm đẩy sự kiện lên Kafka thành công. */
    @Column(name = "published_at")
    private Instant publishedAt;

    public OutboxEventJpaEntity(UUID id,
                                String aggregateType,
                                UUID aggregateId,
                                String eventType,
                                String topic,
                                String payload,
                                OutboxStatus status,
                                int retryCount,
                                Instant createdAt,
                                Instant publishedAt) {
        this.id = id;
        this.aggregateType = aggregateType;
        this.aggregateId = aggregateId;
        this.eventType = eventType;
        this.topic = topic;
        this.payload = payload;
        this.status = status;
        this.retryCount = retryCount;
        this.createdAt = createdAt;
        this.publishedAt = publishedAt;
    }
}
