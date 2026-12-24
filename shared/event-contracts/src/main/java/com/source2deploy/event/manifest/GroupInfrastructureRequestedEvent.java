package com.source2deploy.event.manifest;

import com.source2deploy.event.build.ImageEvidence;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** One command per approved release. Image values are immutable repository@digest references. */
public record GroupInfrastructureRequestedEvent(UUID commandId, UUID releaseGroupId, long manifestVersion,
                                                UUID projectId, String environment, Map<String, String> images,
                                                Map<String, Workload> workloads) {
    public enum Condition { STARTED, READY, COMPLETED }

    public record Workload(int port, ServiceDefinition.Visibility visibility, ServiceDefinition.Readiness readiness,
                           Map<String, String> configRefs, ImageEvidence.Origin origin,
                           @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                           Map<String, Condition> requires) {
        public Workload(int port, ServiceDefinition.Visibility visibility, ServiceDefinition.Readiness readiness,
                        Map<String, String> configRefs, ImageEvidence.Origin origin) {
            this(port, visibility, readiness, configRefs, origin, null);
        }

        public Workload(int port, ServiceDefinition.Visibility visibility, ServiceDefinition.Readiness readiness,
                        Map<String, String> configRefs) {
            this(port, visibility, readiness, configRefs, null);
        }

        public Workload {
            if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid port");
            Objects.requireNonNull(visibility);
            if (requires != null) requires = Map.copyOf(requires);
            configRefs = Map.copyOf(configRefs);
            ServiceDefinition.validateConfigRefs(configRefs);
        }

        public static Workload from(ServiceDefinition service, ImageEvidence.Origin origin) {
            var requires = new java.util.TreeMap<String, Condition>();
            for (var link : service.runtimeLinks()) {
                if (link.requiredStart()) requires.put(link.target(),
                        link.relation().equals("service_started") ? Condition.STARTED : Condition.COMPLETED);
            }
            service.readyAfter().forEach(key -> requires.put(key, Condition.READY));
            return new Workload(service.buildPlan().targetPort(), service.visibility(), service.readiness(),
                    service.configRefs(), origin, requires);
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
