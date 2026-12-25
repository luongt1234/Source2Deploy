package com.source2deploy.event.manifest;

import java.util.Objects;
import java.util.UUID;

/** A request concerns one immutable rollout. Recovery is fenced to one failed revision. */
public record GroupRolloutControl(UUID requestId, UUID commandId, UUID releaseGroupId, UUID projectId,
                                  String environment, long manifestVersion, Operation operation, long expectedRevision) {
    public enum Operation { CANCEL, RETRY_ROLLBACK }
    public enum Outcome { APPLIED, TOO_LATE, STALE }

    public record Result(GroupRolloutControl request, Outcome outcome, long decisionRevision) {
        public Result {
            Objects.requireNonNull(request);
            Objects.requireNonNull(outcome);
            if (decisionRevision<1) throw new IllegalArgumentException("Invalid decision revision");
        }
    }

    public GroupRolloutControl {
        Objects.requireNonNull(requestId);
        Objects.requireNonNull(commandId);
        Objects.requireNonNull(releaseGroupId);
        Objects.requireNonNull(projectId);
        Objects.requireNonNull(operation);
        if (environment==null || !environment.matches("[A-Za-z0-9._-]{1,50}")
                || manifestVersion<1 || expectedRevision<1)
            throw new IllegalArgumentException("Invalid rollout control");
    }
}
