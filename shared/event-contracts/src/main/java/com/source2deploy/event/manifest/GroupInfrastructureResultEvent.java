package com.source2deploy.event.manifest;

import java.util.Map;
import java.util.UUID;

/** PREPARED describes stopped containers, never readiness or deployment success. */
public record GroupInfrastructureResultEvent(UUID commandId, UUID releaseGroupId, long manifestVersion,
                                             UUID projectId, String environment, String network,
                                             Integer loopbackPort, Map<String, String> containers, String errorCode,
                                             Map<String, Target> targets) {
    public record Target(String image, Integer readinessSeconds,
                         Map<String, GroupInfrastructureRequestedEvent.Condition> requires) {
        public Target {
            ServiceDefinition.validateImageReference(image);
            if (readinessSeconds != null && (readinessSeconds < 1 || readinessSeconds > 300))
                throw new IllegalArgumentException("Invalid deadline");
            requires = Map.copyOf(requires);
        }
    }

    public GroupInfrastructureResultEvent(UUID commandId, UUID releaseGroupId, long manifestVersion,
                                          UUID projectId, String environment, String network,
                                          Integer loopbackPort, Map<String, String> containers, String errorCode) {
        this(commandId, releaseGroupId, manifestVersion, projectId, environment, network,
                loopbackPort, containers, errorCode, Map.of());
    }

    public static Map<String, Target> targetsFor(GroupInfrastructureRequestedEvent cmd) {
        if (cmd.workloads().values().stream().anyMatch(w -> w.requires() == null)) return Map.of();
        var targets = new java.util.TreeMap<String, Target>();
        cmd.workloads().forEach((key,w) -> targets.put(key, new Target(cmd.images().get(key),
                w.readiness() == null ? null : w.readiness().timeoutSeconds(), w.requires())));
        return targets;
    }

    public GroupInfrastructureResultEvent {
        targets = targets == null ? Map.of() : Map.copyOf(targets);
        containers = Map.copyOf(containers);
    }
}
