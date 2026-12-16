package com.source2deploy.sourceservice.infrastructure.git;

import com.source2deploy.sourceservice.application.port.output.GitCredentialPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Gọi internal API của project-service để lấy short-lived Git access token cho private repository.
 */
@Component
public class HttpGitCredentialAdapter implements GitCredentialPort {

    private static final Logger log = LoggerFactory.getLogger(HttpGitCredentialAdapter.class);

    private final RestClient restClient;
    private final boolean enabled;

    public HttpGitCredentialAdapter(
            @Value("${source.project-service.url:http://localhost:8081}") String projectServiceUrl,
            @Value("${source.project-service.resolve-credentials-enabled:false}") boolean enabled) {
        this.restClient = RestClient.builder().baseUrl(projectServiceUrl).build();
        this.enabled = enabled;
    }

    @Override
    public Optional<String> resolveAccessToken(UUID githubConnectionId) {
        if (githubConnectionId == null || !enabled) {
            return Optional.empty();
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> body = restClient.get()
                    .uri("/internal/v1/github-connections/{id}/token", githubConnectionId)
                    .retrieve()
                    .body(Map.class);
            if (body != null && body.get("accessToken") instanceof String token && !token.isBlank()) {
                return Optional.of(token);
            }
        } catch (Exception ex) {
            log.warn("Could not resolve Git credential for connection {}: {}", githubConnectionId, ex.getMessage());
        }
        return Optional.empty();
    }
}
