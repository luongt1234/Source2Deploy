package com.source2deploy.event.manifest;

import java.util.Map;
import java.util.UUID;

/** One command per approved release. Image values are immutable repository@digest references. */
public record GroupInfrastructureRequestedEvent(UUID commandId, UUID releaseGroupId, long manifestVersion,
                                                UUID projectId, String environment, Map<String, String> images) {
    public GroupInfrastructureRequestedEvent {
        images = Map.copyOf(images);
        if (images.isEmpty()) throw new IllegalArgumentException("Missing release images");
        images.forEach((key, image) -> {
            ServiceDefinition.validateKey(key);
            ServiceDefinition.validateImageReference(image);
        });
    }
}
