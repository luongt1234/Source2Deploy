package com.source2deploy.deploymentservice.infrastructure.persistence.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "deployment_idempotency_keys", uniqueConstraints = {
        @UniqueConstraint(name = "uq_deploy_idempotency_principal_project_key",
                columnNames = {"principal_id", "project_id", "idempotency_key"})
})
@Getter
@Setter
@NoArgsConstructor
public class DeploymentIdempotencyJpaEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "principal_id", nullable = false, length = 128)
    private String principalId;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "idempotency_key", nullable = false, length = 128)
    private String idempotencyKey;

    @Column(name = "request_fingerprint", nullable = false, length = 64)
    private String requestFingerprint;

    @Column(name = "deployment_id", nullable = false)
    private UUID deploymentId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    public DeploymentIdempotencyJpaEntity(UUID id,
                                          String principalId,
                                          UUID projectId,
                                          String idempotencyKey,
                                          String requestFingerprint,
                                          UUID deploymentId,
                                          Instant createdAt) {
        this.id = id;
        this.principalId = principalId;
        this.projectId = projectId;
        this.idempotencyKey = idempotencyKey;
        this.requestFingerprint = requestFingerprint;
        this.deploymentId = deploymentId;
        this.createdAt = createdAt;
    }
}
