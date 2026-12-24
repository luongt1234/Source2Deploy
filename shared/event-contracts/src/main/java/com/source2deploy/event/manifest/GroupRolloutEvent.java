package com.source2deploy.event.manifest;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Durable decision. STARTING with no startKey requests another observation. */
public record GroupRolloutEvent(UUID commandId, UUID releaseGroupId, UUID projectId, String environment,
                                long manifestVersion, long revision, Phase phase, List<String> startOrder,
                                String startKey, Map<String, Service> services, Failure errorCode,
                                GroupInfrastructureResultEvent.Stable previous) {
    public GroupRolloutEvent(UUID commandId, UUID releaseGroupId, UUID projectId, String environment,
                             long manifestVersion, long revision, Phase phase, List<String> startOrder,
                             String startKey, Map<String, Service> services, Failure errorCode) {
        this(commandId,releaseGroupId,projectId,environment,manifestVersion,revision,phase,startOrder,
                startKey,services,errorCode,null);
    }

    public static final long SWITCH_SECONDS = 90;

    public enum Phase { STARTING, SWITCHING, HEALTHY, ROLLING_BACK, ROLLED_BACK, ROLLBACK_FAILED }
    public enum Status { WAITING, STARTING, RUNNING, READY, COMPLETED, FAILED, SKIPPED, REMOVED }
    public enum Health { UNKNOWN, CHECKING, HEALTHY, UNHEALTHY, NO_PROBE }
    public enum Failure { INVALID_REQUIREMENTS, INGRESS_ERROR, RUNTIME_ERROR, EXITED, UNHEALTHY, TIMEOUT, CANCELLED }
    public record Service(String image, Status status, Health health, Instant deadline) {}

    public GroupRolloutEvent {
        startOrder = List.copyOf(startOrder);
        services = Map.copyOf(services);
    }
}
