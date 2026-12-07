package com.source2deploy.deploymentservice.application.port.output;

import java.util.Optional;
import java.util.UUID;

public interface IdempotencyPort {
    Optional<IdempotencyRecord> find(String principalId, UUID projectId, String idempotencyKey);
    void save(String principalId, UUID projectId, String idempotencyKey, String requestFingerprint, UUID deploymentId);

    record IdempotencyRecord(String requestFingerprint, UUID deploymentId) {}
}
