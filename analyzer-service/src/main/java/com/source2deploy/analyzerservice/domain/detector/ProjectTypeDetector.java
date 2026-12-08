package com.source2deploy.analyzerservice.domain.detector;

import com.source2deploy.analyzerservice.domain.model.AnalysisSignal;
import com.source2deploy.analyzerservice.domain.model.BuildConfiguration;

import java.util.List;
import java.util.Optional;

/**
 * Independent stack detector evaluating config, structure, and source/entry-point signals for a single appRoot.
 */
public interface ProjectTypeDetector {

    String stackName();

    Optional<StackDetection> detect(RepositoryIndex.AppView view);

    record StackDetection(
            String appRoot,
            String language,
            String framework,
            String runtimeVersion,
            String buildTool,
            int port,
            int score,
            boolean deployable,
            BuildConfiguration buildConfiguration,
            List<AnalysisSignal> signals,
            List<String> warnings
    ) {
        public StackDetection {
            signals = signals != null ? List.copyOf(signals) : List.of();
            warnings = warnings != null ? List.copyOf(warnings) : List.of();
        }
    }
}
