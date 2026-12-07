package com.source2deploy.deploymentservice.infrastructure.persistence;

import com.source2deploy.deploymentservice.application.port.output.DeploymentInboxPort;
import com.source2deploy.deploymentservice.infrastructure.persistence.entity.DeploymentInboxEventJpaEntity;
import com.source2deploy.deploymentservice.infrastructure.persistence.repository.SpringDataDeploymentInboxRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;

@Component
public class JpaDeploymentInboxAdapter implements DeploymentInboxPort {

    private final SpringDataDeploymentInboxRepository repository;

    public JpaDeploymentInboxAdapter(SpringDataDeploymentInboxRepository repository) {
        this.repository = repository;
    }

    @Override
    public boolean alreadyProcessed(String consumerName, UUID eventId) {
        return eventId != null && repository.existsByConsumerNameAndEventId(consumerName, eventId);
    }

    @Override
    public void recordProcessed(String consumerName, UUID eventId, UUID deploymentId, String eventType, String outcome) {
        if (eventId == null) {
            return;
        }
        repository.save(new DeploymentInboxEventJpaEntity(
                UUID.randomUUID(),
                consumerName,
                eventId,
                deploymentId,
                eventType,
                outcome,
                Instant.now()
        ));
    }
}
