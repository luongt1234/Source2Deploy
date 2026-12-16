package com.source2deploy.analyzerservice.application.port.output;

import com.source2deploy.analyzerservice.domain.model.AnalysisJob;

import java.util.UUID;

public interface AnalysisEventPublisherPort {

    void publishAnalysisCompleted(AnalysisJob job);

    void publishAnalysisCompleted(AnalysisJob job, UUID stageExecutionId, UUID sourceSnapshotId);

    void publishAnalysisFailed(AnalysisJob job, String reason);

    void publishAnalysisFailed(AnalysisJob job, UUID stageExecutionId, String errorCode, String reason);
}
