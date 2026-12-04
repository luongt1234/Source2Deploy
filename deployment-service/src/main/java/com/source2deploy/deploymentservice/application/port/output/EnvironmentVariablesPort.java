package com.source2deploy.deploymentservice.application.port.output;

import java.util.Map;
import java.util.UUID;

public interface EnvironmentVariablesPort {
    Map<String, String> storeAndRedact(UUID deploymentId, Map<String, String> rawEnvVars);
    Map<String, String> resolveSecretReferences(UUID deploymentId);
}
