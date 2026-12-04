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

    @Column(name = "var_value", nullable = false, columnDefinition = "TEXT")
    private String varValue;

    @Column(name = "is_sensitive", nullable = false)
    private boolean sensitive;

    public DeploymentEnvVarJpaEntity(UUID id,
                                     UUID deploymentId,
                                     String varKey,
                                     String secretRef,
                                     String varValue,
                                     boolean sensitive) {
        this.id = id;
        this.deploymentId = deploymentId;
        this.varKey = varKey;
        this.secretRef = secretRef;
        this.varValue = varValue;
        this.sensitive = sensitive;
    }
}
