package com.source2deploy.event.manifest;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Immutable approval snapshot. A proposal alone is never a release instruction. */
public record ApprovedRelease(UUID releaseGroupId, DeploymentManifest manifest, String environment,
                              List<String> selectedServices, FailurePolicy failurePolicy, int maxParallelBuilds) {
    public enum FailurePolicy { ALL_OR_NOTHING }

    public ApprovedRelease {
        Objects.requireNonNull(releaseGroupId, "releaseGroupId");
        Objects.requireNonNull(manifest, "manifest");
        Objects.requireNonNull(failurePolicy, "failurePolicy");
        if (environment == null || environment.isBlank() || maxParallelBuilds < 1)
            throw new IllegalArgumentException("Invalid release environment or parallelism");
        selectedServices = List.copyOf(selectedServices);
        var remaining = new HashSet<>(selectedServices);
        if (remaining.isEmpty() || remaining.size() != selectedServices.size())
            throw new IllegalArgumentException("Select one or more distinct services");
        manifest.services().forEach(service -> remaining.remove(service.serviceKey()));
        if (!remaining.isEmpty()) throw new IllegalArgumentException("Unknown service in selection");
        var selected = new HashSet<>(selectedServices);
        for (var service : manifest.services()) {
            if (selected.contains(service.serviceKey()) && !selected.containsAll(ManifestDependencies.waits(service)))
                throw new IllegalArgumentException("Missing required service for " + service.serviceKey());
        }
    }
}
