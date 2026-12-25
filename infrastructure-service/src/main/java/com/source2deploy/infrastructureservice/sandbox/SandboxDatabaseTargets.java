package com.source2deploy.infrastructureservice.sandbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/** Only the operator config can select a server and migration credentials. */
@ConfigurationProperties("release.sandbox")
record SandboxDatabaseTargets(List<Target> targets) {
    SandboxDatabaseTargets {
        targets = targets == null ? List.of() : List.copyOf(targets);
    }

    record Target(UUID projectId, String environment, String serviceKey, String databaseName,
                  String host, int port, String username, Path passwordFile, String runtimeRole, String containerId) {}

    Target resolve(UUID project, String env, String service, String name) {
        var matches = targets.stream().filter(t -> project.equals(t.projectId()) && env.equals(t.environment())
                && service.equals(t.serviceKey()) && name.equals(t.databaseName())).toList();
        if (matches.size() != 1) throw new SandboxPolicy.Denied("DATABASE_DENIED");
        var t = matches.getFirst();
        if (t.host() == null || !t.host().matches("[a-zA-Z0-9.-]+") || t.port() < 1 || t.port() > 65535
                || t.passwordFile() == null || !identifier(name) || !identifier(t.username())
                || !identifier(t.runtimeRole()) || t.username().equals(t.runtimeRole())
                || targets.stream().anyMatch(other -> other != t && t.host().equalsIgnoreCase(other.host())
                    && t.port() == other.port() && (name.equals(other.databaseName())
                    || t.runtimeRole().equals(other.runtimeRole()) || t.username().equals(other.username())
                    || t.username().equals(other.runtimeRole()) || t.runtimeRole().equals(other.username()))))
            throw new SandboxPolicy.Denied("DATABASE_DENIED");
        return t;
    }

    private static boolean identifier(String value) {
        return value != null && value.matches("[a-z][a-z0-9_]{0,62}") && !value.startsWith("pg_")
                && !List.of("postgres","public","template0","template1").contains(value);
    }
}
