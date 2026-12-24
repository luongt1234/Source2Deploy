package com.source2deploy.event.manifest;

import java.util.Map;
import java.util.UUID;

/** PREPARED describes stopped containers, never readiness or deployment success. */
public record GroupInfrastructureResultEvent(UUID commandId, UUID releaseGroupId, long manifestVersion,
                                             UUID projectId, String environment, String network,
                                             Integer loopbackPort, Map<String, String> containers, String errorCode) {
    public GroupInfrastructureResultEvent {
        containers = Map.copyOf(containers);
    }
}
