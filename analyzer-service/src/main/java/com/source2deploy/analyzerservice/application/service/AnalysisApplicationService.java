package com.source2deploy.analyzerservice.application.service;

import com.source2deploy.analyzerservice.application.port.output.AnalysisEventPublisherPort;
import com.source2deploy.analyzerservice.domain.exception.AnalysisJobNotFoundException;
import com.source2deploy.analyzerservice.domain.model.AnalysisJob;
import com.source2deploy.analyzerservice.domain.model.AnalysisResult;
import com.source2deploy.analyzerservice.domain.repository.AnalysisJobRepository;

import java.util.UUID;

public class AnalysisApplicationService {

    private final AnalysisJobRepository repository;
    private final AnalysisEventPublisherPort publisher;

    public AnalysisApplicationService(AnalysisJobRepository repository, AnalysisEventPublisherPort publisher) {
        this.repository = repository;
        this.publisher = publisher;
    }

    public AnalysisJob analyze(UUID deploymentId, UUID projectId, String repositoryUrl) {
        return analyze(UUID.randomUUID(), deploymentId, null, projectId, null, repositoryUrl);
    }

    public AnalysisJob analyze(UUID commandId,
                               UUID deploymentId,
                               UUID stageExecutionId,
                               UUID projectId,
                               UUID sourceSnapshotId,
                               String repositoryUrl) {
        UUID jobId = commandId != null ? commandId : UUID.randomUUID();
        AnalysisJob saved = repository.findById(jobId).orElseGet(() -> {
            AnalysisJob job = AnalysisJob.createWithId(jobId, deploymentId, projectId);
            AnalysisResult detected = new AnalysisResult(
                    "Java",
                    "Spring Boot",
                    "21",
                    "maven",
                    8080,
                    "Dockerfile"
            );
            job.complete(detected);
            return repository.save(job);
        });

        publisher.publishAnalysisCompleted(saved, stageExecutionId, sourceSnapshotId);
        return saved;
    }

    public AnalysisJob getJobById(UUID id) {
        return repository.findById(id)
                .orElseThrow(() -> new AnalysisJobNotFoundException(id));
    }
}
