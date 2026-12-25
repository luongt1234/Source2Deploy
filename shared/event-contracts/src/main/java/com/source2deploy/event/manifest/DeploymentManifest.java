package com.source2deploy.event.manifest;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

public record DeploymentManifest(int schemaVersion, long manifestVersion,
                                 ManifestSource source, List<ServiceDefinition> services) {
    public static final int CURRENT_SCHEMA_VERSION = 1;

    public DeploymentManifest {
        if (schemaVersion != CURRENT_SCHEMA_VERSION || manifestVersion < 1)
            throw new IllegalArgumentException("Invalid manifest schema or revision");
        Objects.requireNonNull(source, "source");
        services = List.copyOf(services);
        if (services.isEmpty()) throw new IllegalArgumentException("Empty service list");
        var keys = new HashSet<String>();
        for (var service : services) {
            if (!keys.add(service.serviceKey()))
                throw new IllegalArgumentException("Duplicate serviceKey");
            if (!source.sourceSnapshotId().equals(service.buildPlan().sourceSnapshotId()))
                throw new IllegalArgumentException("Build plan refers to another snapshot");
        }
        ManifestDependencies.validate(services);
    }
}
