package com.source2deploy.deploymentservice.infrastructure.persistence;

import com.source2deploy.deploymentservice.application.port.output.EnvironmentVariablesPort;
import com.source2deploy.deploymentservice.infrastructure.persistence.entity.DeploymentEnvVarJpaEntity;
import com.source2deploy.deploymentservice.infrastructure.persistence.repository.SpringDataDeploymentEnvVarRepository;
import com.source2deploy.deploymentservice.infrastructure.security.EnvVarCipher;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Encrypts environment variable values using AES-256-GCM (AAD bound to deploymentId + varKey)
 * before storing them in deployment_env_vars and exposes only secret references
 * ("s2d-secret://<deploymentId>/<key>") to outbox payloads and events.
 */
@Component
public class JpaEnvironmentVariablesAdapter implements EnvironmentVariablesPort {

    private static final String SECRET_REF_PREFIX = "s2d-secret://";
    private final SpringDataDeploymentEnvVarRepository repository;
    private final EnvVarCipher cipher;

    public JpaEnvironmentVariablesAdapter(SpringDataDeploymentEnvVarRepository repository,
                                          EnvVarCipher cipher) {
        this.repository = repository;
        this.cipher = cipher;
    }

    @Override
    public Map<String, String> storeAndRedact(UUID deploymentId, Map<String, String> rawEnvVars) {
        if (rawEnvVars == null || rawEnvVars.isEmpty()) {
            return Map.of();
        }
        Map<String, String> maskedRefs = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : rawEnvVars.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()) {
                continue;
            }
            String key = entry.getKey().trim();
            String value = entry.getValue() != null ? entry.getValue() : "";
            String secretRef = SECRET_REF_PREFIX + deploymentId + "/" + key;
            String encrypted = cipher.encrypt(deploymentId, key, value);
            repository.save(new DeploymentEnvVarJpaEntity(
                    UUID.randomUUID(),
                    deploymentId,
                    key,
                    secretRef,
                    encrypted,
                    EnvVarCipher.ALGORITHM,
                    true
            ));
            maskedRefs.put(key, secretRef);
        }
        return maskedRefs;
    }

    @Override
    public Map<String, String> resolveSecretReferences(UUID deploymentId) {
        Map<String, String> refs = new LinkedHashMap<>();
        for (DeploymentEnvVarJpaEntity entity : repository.findByDeploymentId(deploymentId)) {
            refs.put(entity.getVarKey(), entity.getSecretRef());
        }
        return refs;
    }

    public Optional<String> decryptValue(UUID deploymentId, String varKey) {
        return repository.findByDeploymentId(deploymentId).stream()
                .filter(e -> varKey.equals(e.getVarKey()) && e.getEncryptedValue() != null)
                .findFirst()
                .map(e -> cipher.decrypt(deploymentId, varKey, e.getEncryptedValue()));
    }
}
