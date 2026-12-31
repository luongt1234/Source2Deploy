package com.source2deploy.deploymentservice.application.port.output;

import java.util.Optional;
import java.util.UUID;

/**
 * Serializes concurrent creation requests per project and checks whether another
 * single-app deployment, release group, or rollout is already active for that project.
 */
public interface ProjectConcurrencyGuardPort {

    /**
     * Acquires a transaction-scoped lock for {@code projectId} and returns the ID of any currently
     * active single-app deployment or release group, or empty if the project is idle.
     */
    Optional<UUID> lockAndFindActiveRun(UUID projectId);
}
