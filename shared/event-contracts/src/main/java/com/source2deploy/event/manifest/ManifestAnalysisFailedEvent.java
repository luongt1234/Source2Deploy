package com.source2deploy.event.manifest;

import java.time.Instant;
import java.util.Objects;

public record ManifestAnalysisFailedEvent(ManifestAnalysisRef analysis, ManifestSource source,
                                          String errorCode, Instant failedAt) {
    public ManifestAnalysisFailedEvent {
        Objects.requireNonNull(analysis, "analysis");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(failedAt, "failedAt");
        if (errorCode == null || errorCode.isBlank()) throw new IllegalArgumentException("Missing errorCode");
    }
}
