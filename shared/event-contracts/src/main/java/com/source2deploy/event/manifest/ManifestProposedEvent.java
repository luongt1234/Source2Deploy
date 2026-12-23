package com.source2deploy.event.manifest;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

public record ManifestProposedEvent(ManifestAnalysisRef analysis, DeploymentManifest draft,
                                    List<Finding> findings, Instant analyzedAt) {
    public ManifestProposedEvent {
        Objects.requireNonNull(analysis, "analysis");
        Objects.requireNonNull(draft, "draft");
        Objects.requireNonNull(analyzedAt, "analyzedAt");
        findings = List.copyOf(findings);
    }

    /** A finding can describe an unclassified component without a runnable plan. */
    public record Finding(String appRoot, String evidencePath, String detector, int confidence,
                          List<String> warnings, List<String> confirmationFields) {
        public Finding {
            if (appRoot == null || appRoot.isBlank() || evidencePath == null || evidencePath.isBlank()
                    || detector == null || detector.isBlank() || confidence < 0 || confidence > 100)
                throw new IllegalArgumentException("Invalid detection evidence");
            warnings = List.copyOf(warnings);
            confirmationFields = List.copyOf(confirmationFields);
        }
    }
}
