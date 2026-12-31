package com.source2deploy.deploymentservice.infrastructure.persistence.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

@Entity
@Table(name = "deployment_env_vars", uniqueConstraints = {
        @UniqueConstraint(name = "uq_deploy_env_vars_dep_key", columnNames = {"deployment_id", "var_key"})
})
@Getter
@Setter
@NoArgsConstructor
public class DeploymentEnvVarJpaEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "deployment_id", nullable = false)
    private UUID deploymentId;

    @Column(name = "var_key", nullable = false, length = 255)
    private String varKey;

    @Column(name = "secret_ref", nullable = false, length = 255)
    private String secretRef;

    @Column(name = "encrypted_value", columnDefinition = "TEXT")
    private String encryptedValue;

    @Column(name = "encryption_alg", nullable = false, length = 32)
    private String encryptionAlg;

    @Column(name = "is_sensitive", nullable = false)
    private boolean sensitive;

    public DeploymentEnvVarJpaEntity(UUID id,
                                     UUID deploymentId,
                                     String varKey,
                                     String secretRef,
                                     String encryptedValue,
                                     String encryptionAlg,
                                     boolean sensitive) {
        this.id = id;
        this.deploymentId = deploymentId;
        this.varKey = varKey;
        this.secretRef = secretRef;
        this.encryptedValue = encryptedValue;
        this.encryptionAlg = encryptionAlg;
        this.sensitive = sensitive;
    }
}
