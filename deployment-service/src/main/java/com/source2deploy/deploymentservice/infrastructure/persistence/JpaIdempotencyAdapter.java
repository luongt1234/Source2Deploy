package com.source2deploy.deploymentservice.infrastructure.persistence;

import com.source2deploy.deploymentservice.application.port.output.IdempotencyPort;
import com.source2deploy.deploymentservice.infrastructure.persistence.entity.DeploymentIdempotencyJpaEntity;
import com.source2deploy.deploymentservice.infrastructure.persistence.repository.SpringDataDeploymentIdempotencyRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Component
public class JpaIdempotencyAdapter implements IdempotencyPort {

    private final SpringDataDeploymentIdempotencyRepository repository;

    public JpaIdempotencyAdapter(SpringDataDeploymentIdempotencyRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<IdempotencyRecord> find(String principalId, UUID projectId, String idempotencyKey) {
        return repository.findByPrincipalIdAndProjectIdAndIdempotencyKey(principalId, projectId, idempotencyKey)
                .map(e -> new IdempotencyRecord(e.getRequestFingerprint(), e.getDeploymentId()));
    }

    @Override
    public void save(String principalId, UUID projectId, String idempotencyKey, String requestFingerprint, UUID deploymentId) {
        repository.save(new DeploymentIdempotencyJpaEntity(
                UUID.randomUUID(),
                principalId,
                projectId,
                idempotencyKey,
                requestFingerprint,
                deploymentId,
                Instant.now()
        ));
    }
}
