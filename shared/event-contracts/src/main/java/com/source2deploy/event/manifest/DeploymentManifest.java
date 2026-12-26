package com.source2deploy.event.manifest;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public record DeploymentManifest(int schemaVersion, long manifestVersion,
                                 ManifestSource source, List<ServiceDefinition> services,
                                 @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, ManifestSource> sources) {
    public static final int CURRENT_SCHEMA_VERSION = 1;

    public DeploymentManifest(int schemaVersion, long manifestVersion,
                              ManifestSource source, List<ServiceDefinition> services) {
        this(schemaVersion, manifestVersion, source, services, Map.of());
    }

    public DeploymentManifest {
        if (schemaVersion != CURRENT_SCHEMA_VERSION || manifestVersion < 1)
            throw new IllegalArgumentException("Invalid manifest schema or revision");
        Objects.requireNonNull(source, "source");
        services = List.copyOf(services);
        if (services.isEmpty()) throw new IllegalArgumentException("Empty service list");
        sources = sources == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(sources));

        var snapshotIds = new HashSet<UUID>();
        if (sources.isEmpty()) {
            snapshotIds.add(source.sourceSnapshotId());
        } else {
            boolean containsPrimary = false;
            for (var entry : sources.entrySet()) {
                ServiceDefinition.validateKey(entry.getKey());
                ManifestSource item = Objects.requireNonNull(entry.getValue(), "source entry");
                if (!source.projectId().equals(item.projectId()))
                    throw new IllegalArgumentException("Cross-project source in manifest");
                if (!snapshotIds.add(item.sourceSnapshotId()))
                    throw new IllegalArgumentException("Duplicate snapshot in manifest sources");
                if (source.equals(item)) containsPrimary = true;
            }
            if (!containsPrimary) throw new IllegalArgumentException("Primary source missing from sources");
        }

        var keys = new HashSet<String>();
        for (var service : services) {
            if (!keys.add(service.serviceKey()))
                throw new IllegalArgumentException("Duplicate serviceKey");
            if (!snapshotIds.contains(service.buildPlan().sourceSnapshotId()))
                throw new IllegalArgumentException("Build plan refers to another snapshot");
        }
        ManifestDependencies.validate(services);
    }

    public ManifestSource sourceFor(ServiceDefinition service) {
        return sourceForSnapshot(service.buildPlan().sourceSnapshotId());
    }

    public ManifestSource sourceForSnapshot(UUID snapshotId) {
        if (sources.isEmpty()) {
            if (source.sourceSnapshotId().equals(snapshotId)) return source;
            throw new IllegalArgumentException("Unknown snapshot " + snapshotId);
        }
        return sources.values().stream()
                .filter(s -> s.sourceSnapshotId().equals(snapshotId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown snapshot " + snapshotId));
    }
}
