package com.source2deploy.event.manifest;

import java.time.Instant;
import java.util.Objects;

public record ManifestAnalysisRequestedEvent(ManifestAnalysisRef analysis, ManifestSource source,
                                             String storagePath, Instant requestedAt) {
    public ManifestAnalysisRequestedEvent {
        Objects.requireNonNull(analysis, "analysis");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(requestedAt, "requestedAt");
        if (storagePath == null || storagePath.isBlank()) throw new IllegalArgumentException("Missing storagePath");
    }
}
