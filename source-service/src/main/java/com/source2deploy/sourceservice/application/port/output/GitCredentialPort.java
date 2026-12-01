package com.source2deploy.sourceservice.application.port.output;

import java.util.Optional;
import java.util.UUID;

public interface GitCredentialPort {
    Optional<String> resolveAccessToken(UUID githubConnectionId);
}
