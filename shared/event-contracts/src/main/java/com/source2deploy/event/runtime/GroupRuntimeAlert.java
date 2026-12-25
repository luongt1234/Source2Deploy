package com.source2deploy.event.runtime;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record GroupRuntimeAlert(UUID commandId, UUID releaseGroupId, UUID projectId, String environment,
                                long manifestVersion, long revision, Instant detectedAt, Reason reason) {
    public enum Reason { ROLLOUT_TIMEOUT, ROLLBACK_FAILED }

    public GroupRuntimeAlert {
        Objects.requireNonNull(commandId);
        Objects.requireNonNull(releaseGroupId);
        Objects.requireNonNull(projectId);
        Objects.requireNonNull(detectedAt);
        Objects.requireNonNull(reason);
        if (revision<1 || manifestVersion<1 || environment==null || !environment.matches("[A-Za-z0-9._-]{1,50}"))
            throw new IllegalArgumentException("Invalid alert scope");
    }
}
