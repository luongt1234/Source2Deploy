package com.source2deploy.event.manifest;

import com.source2deploy.event.build.ImageEvidence;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** One command per approved release. Image values are immutable repository@digest references. */
public record GroupInfrastructureRequestedEvent(UUID commandId, UUID releaseGroupId, long manifestVersion,
                                                UUID projectId, String environment, Map<String, String> images,
                                                Map<String, Workload> workloads) {
    public record Workload(int port, ServiceDefinition.Visibility visibility, ServiceDefinition.Readiness readiness,
                           Map<String, String> configRefs, ImageEvidence.Origin origin) {
        public Workload(int port, ServiceDefinition.Visibility visibility, ServiceDefinition.Readiness readiness,
                        Map<String, String> configRefs) {
            this(port, visibility, readiness, configRefs, null);
        }

        public Workload {
            if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid port");
            Objects.requireNonNull(visibility);
            configRefs = Map.copyOf(configRefs);
            ServiceDefinition.validateConfigRefs(configRefs);
        }

        public static Workload from(ServiceDefinition service, ImageEvidence.Origin origin) {
            return new Workload(service.buildPlan().targetPort(), service.visibility(), service.readiness(),
                    service.configRefs(), origin);
        }
    }

    // Already queued commands predate runtime specifications. Never infer visibility for them.
    public GroupInfrastructureRequestedEvent(UUID commandId, UUID releaseGroupId, long manifestVersion,
                                             UUID projectId, String environment, Map<String, String> images) {
        this(commandId, releaseGroupId, manifestVersion, projectId, environment, images, Map.of());
    }

    public GroupInfrastructureRequestedEvent {
        Objects.requireNonNull(commandId);
        Objects.requireNonNull(releaseGroupId);
        Objects.requireNonNull(projectId);
        if (manifestVersion < 1 || environment == null || environment.isBlank())
            throw new IllegalArgumentException("Invalid release scope");
        images = Map.copyOf(images);
        workloads = workloads == null ? Map.of() : Map.copyOf(workloads);
        if (!workloads.isEmpty() && !workloads.keySet().equals(images.keySet()))
            throw new IllegalArgumentException("Workload and image sets differ");
        if (images.isEmpty()) throw new IllegalArgumentException("Missing release images");
        images.forEach((key, image) -> {
            ServiceDefinition.validateKey(key);
            ServiceDefinition.validateImageReference(image);
        });
    }
}
