package com.source2deploy.event.manifest;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Durable decision. STARTING with no startKey requests another observation. */
public record GroupRolloutEvent(UUID commandId, UUID releaseGroupId, UUID projectId, String environment,
                                long manifestVersion, long revision, Phase phase, List<String> startOrder,
                                String startKey, Map<String, Service> services, Failure errorCode) {
    public enum Phase { STARTING, HEALTHY, ROLLING_BACK, ROLLED_BACK, ROLLBACK_FAILED }
    public enum Status { WAITING, STARTING, RUNNING, READY, COMPLETED, FAILED, SKIPPED, REMOVED }
    public enum Health { UNKNOWN, CHECKING, HEALTHY, UNHEALTHY, NO_PROBE }
    public enum Failure { INVALID_REQUIREMENTS, RUNTIME_ERROR, EXITED, UNHEALTHY, TIMEOUT }
    public record Service(String image, Status status, Health health, Instant deadline) {}

    public GroupRolloutEvent {
        startOrder = List.copyOf(startOrder);
        services = Map.copyOf(services);
    }
}
