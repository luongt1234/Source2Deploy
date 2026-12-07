package com.source2deploy.deploymentservice.infrastructure.persistence.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "deployment_outbox_events", indexes = {
        @Index(name = "idx_deploy_outbox_pending", columnList = "status, next_retry_at, created_at"),
        @Index(name = "idx_deploy_outbox_deployment_id", columnList = "deployment_id")
})
@Getter
@Setter
@NoArgsConstructor
public class DeploymentOutboxEventJpaEntity {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_CLAIMED = "CLAIMED";
    public static final String STATUS_PUBLISHED = "PUBLISHED";
    public static final String STATUS_CANCELLED = "CANCELLED";
    public static final String STATUS_DEAD_LETTER = "DEAD_LETTER";

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "deployment_id", nullable = false)
    private UUID deploymentId;

    @Column(name = "stage_execution_id")
    private UUID stageExecutionId;

    @Column(name = "topic", nullable = false, length = 100)
    private String topic;

    @Column(name = "partition_key", nullable = false, length = 128)
    private String partitionKey;

    @Column(name = "event_type", nullable = false, length = 100)
    private String eventType;

    @Column(name = "payload", nullable = false, columnDefinition = "TEXT")
    private String payload;

    @Column(name = "status", nullable = false, length = 30)
    private String status;

    @Column(name = "retry_count", nullable = false)
    private int retryCount;

    @Column(name = "next_retry_at", nullable = false)
    private Instant nextRetryAt;

    @Column(name = "claimed_by", length = 128)
    private String claimedBy;

    @Column(name = "claim_expires_at")
    private Instant claimExpiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(name = "last_error", columnDefinition = "TEXT")
    private String lastError;

    public DeploymentOutboxEventJpaEntity(UUID id,
                                          UUID deploymentId,
                                          UUID stageExecutionId,
                                          String topic,
                                          String partitionKey,
                                          String eventType,
                                          String payload,
                                          String status,
                                          int retryCount,
                                          Instant nextRetryAt,
                                          Instant createdAt) {
        this.id = id;
        this.deploymentId = deploymentId;
        this.stageExecutionId = stageExecutionId;
        this.topic = topic;
        this.partitionKey = partitionKey;
        this.eventType = eventType;
        this.payload = payload;
        this.status = status;
        this.retryCount = retryCount;
        this.nextRetryAt = nextRetryAt;
        this.createdAt = createdAt;
    }
}
