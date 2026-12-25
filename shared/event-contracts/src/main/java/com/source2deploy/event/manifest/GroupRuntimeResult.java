package com.source2deploy.event.manifest;

import java.util.Map;
import java.util.UUID;

/** Snapshot of the reserved engine after exactly one rollout decision. */
public record GroupRuntimeResult(UUID commandId, UUID releaseGroupId, long revision,
                                 Outcome outcome, Map<String, State> states) {
    public enum Outcome { OBSERVED, SWITCHED, RESTORED, REMOVED, ERROR }
    public enum State { CREATED, RUNNING, CHECKING, HEALTHY, UNHEALTHY, EXITED_ZERO, FAILED }
    public GroupRuntimeResult {
        states = Map.copyOf(states);
        java.util.Objects.requireNonNull(outcome);
    }
}
