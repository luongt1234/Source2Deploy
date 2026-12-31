package com.source2deploy.event.project;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Published by project-service via its transactional outbox whenever a principal's repository grant
 * is created or revoked, carrying a strictly monotonic per-tuple revision to prevent out-of-order replays.
 */
public record ProjectGrantChangedEvent(
        UUID projectId,
        String sourceKey,
        String repositoryUrl,
        String environment,
        String principal,
        Action action,
        long revision,
        Instant changedAt
) {
    public enum Action {
        GRANTED,
        REVOKED
    }

    public ProjectGrantChangedEvent {
        Objects.requireNonNull(projectId, "projectId");
        sourceKey = requireNonBlank(sourceKey, "sourceKey");
        repositoryUrl = requireNonBlank(repositoryUrl, "repositoryUrl");
        environment = requireNonBlank(environment, "environment");
        principal = requireNonBlank(principal, "principal");
        Objects.requireNonNull(action, "action");
        if (revision < 1) {
            throw new IllegalArgumentException("revision must be >= 1");
        }
        Objects.requireNonNull(changedAt, "changedAt");
    }

    private static String requireNonBlank(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}
