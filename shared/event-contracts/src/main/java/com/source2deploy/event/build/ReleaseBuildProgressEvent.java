package com.source2deploy.event.build;

import com.source2deploy.event.manifest.ServiceDefinition;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Only bounded identifiers, counters and known states may be projected to monitoring. */
public record ReleaseBuildProgressEvent(UUID releaseGroupId, UUID deploymentId, String serviceKey,
                                        UUID jobId, int attempt, String status, String groupStatus,
                                        Map<String, Long> statusCounts, List<String> blockingServices) {
    private static final Set<String> STATES = Set.of("PENDING", "BUILDING", "BLOCKED", "FAILED",
            "BUILD_SUCCEEDED", "CANCEL_REQUESTED", "CANCELLED");

    public ReleaseBuildProgressEvent {
        Objects.requireNonNull(releaseGroupId);
        Objects.requireNonNull(deploymentId);
        Objects.requireNonNull(jobId);
        ServiceDefinition.validateKey(serviceKey);
        statusCounts = Map.copyOf(statusCounts);
        blockingServices = List.copyOf(blockingServices);
        blockingServices.forEach(ServiceDefinition::validateKey);
        if (attempt < 1 || !STATES.contains(status) || !STATES.containsAll(statusCounts.keySet())
                || !Set.of("BUILDING", "BUILD_SUCCEEDED", "BUILD_FAILED", "PARTIALLY_FAILED", "CANCEL_REQUESTED", "CANCELLED")
                        .contains(groupStatus) || statusCounts.values().stream().anyMatch(count -> count < 0))
            throw new IllegalArgumentException("Invalid release progress");
    }
}
