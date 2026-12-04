package com.source2deploy.deploymentservice.infrastructure.persistence.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "deployment_inbox_events", uniqueConstraints = {
        @UniqueConstraint(name = "uq_deployment_inbox_consumer_event", columnNames = {"consumer_name", "event_id"})
})
@Getter
@Setter
@NoArgsConstructor
public class DeploymentInboxEventJpaEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "consumer_name", nullable = false, length = 100)
    private String consumerName;

    @Column(name = "event_id", nullable = false)
    private UUID eventId;

    @Column(name = "deployment_id")
    private UUID deploymentId;

    @Column(name = "event_type", nullable = false, length = 100)
    private String eventType;

    @Column(name = "outcome", nullable = false, length = 50)
    private String outcome;

    @Column(name = "processed_at", nullable = false, updatable = false)
    private Instant processedAt;

    public DeploymentInboxEventJpaEntity(UUID id,
                                         String consumerName,
                                         UUID eventId,
                                         UUID deploymentId,
                                         String eventType,
                                         String outcome,
                                         Instant processedAt) {
        this.id = id;
        this.consumerName = consumerName;
        this.eventId = eventId;
        this.deploymentId = deploymentId;
        this.eventType = eventType;
        this.outcome = outcome;
        this.processedAt = processedAt;
    }
}
