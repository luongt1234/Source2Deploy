package com.source2deploy.deploymentservice.application.port.output;

import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.manifest.ManifestAnalysisRequestedEvent;

import java.util.UUID;

public interface DeploymentOutboxPort {
    default void enqueueManifestAnalysis(ManifestAnalysisRequestedEvent request) {
        var ref = request.analysis();
        enqueue(ref.commandId(), ref.deploymentId(), ref.stageExecutionId(),
                KafkaTopics.MANIFEST_ANALYSIS_EVENTS, ref.releaseGroupId().toString(),
                "ManifestAnalysisRequestedEvent", request);
    }

    void enqueue(UUID commandId,
                 UUID deploymentId,
                 UUID stageExecutionId,
                 String topic,
                 String partitionKey,
                 String eventType,
                 Object payload);

    int cancelPendingForDeployment(UUID deploymentId);

    boolean hasDispatchedCommand(UUID deploymentId);
}
