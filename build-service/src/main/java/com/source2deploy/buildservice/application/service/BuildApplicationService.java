package com.source2deploy.buildservice.application.service;

import com.source2deploy.buildservice.application.port.output.BuildEventPublisherPort;
import com.source2deploy.buildservice.application.port.output.RegistryEventPublisherPort;
import com.source2deploy.buildservice.domain.model.BuildJob;
import com.source2deploy.buildservice.domain.model.ContainerImage;
import com.source2deploy.buildservice.domain.repository.BuildJobRepository;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.UUID;

public class BuildApplicationService {

    private final BuildJobRepository repository;
    private final BuildEventPublisherPort publisher;

    private final RegistryApplicationService registry;
    private final RegistryEventPublisherPort imageEvents;
    private final TransactionTemplate transactions;

    public BuildApplicationService(BuildJobRepository repository, BuildEventPublisherPort publisher,
                                   RegistryApplicationService registry, RegistryEventPublisherPort imageEvents,
                                   TransactionTemplate transactions) {
        this.repository = repository;
        this.publisher = publisher;
        this.registry = registry;
        this.imageEvents = imageEvents;
        this.transactions = transactions;
    }

    public BuildJob triggerBuild(UUID buildId, UUID deploymentId, UUID projectId, String commitHash) {
        return triggerBuild(buildId, deploymentId, null, projectId, commitHash, "Dockerfile", "maven");
    }

    public BuildJob triggerBuild(UUID buildId,
                                 UUID deploymentId,
                                 UUID stageExecutionId,
                                 UUID projectId,
                                 String commitHash,
                                 String dockerfilePath,
                                 String buildTool) {
        UUID stableId = buildId != null ? buildId : UUID.randomUUID();
        String repoName = "source2deploy/" + projectId;
        BuildJob saved = transactions.execute(status -> repository.findById(stableId).orElseGet(() -> {
            BuildJob job = BuildJob.create(stableId, deploymentId, projectId);
            job.startBuilding();
            String tag = commitHash != null && commitHash.length() >= 7 ? commitHash.substring(0, 7) : "latest";
            ContainerImage image = registry.recordImage(stableId, deploymentId, projectId, repoName, tag);
            String msg = "Simulated build (" + buildTool + ", " + dockerfilePath + ")";
            job.succeed(repoName + ":" + tag, image.getImageDigest(), 12500L, msg);
            return repository.save(job);
        }));

        imageEvents.publishImagePushed(registry.getImageById(stableId));
        if (stageExecutionId == null) {
            publisher.publishBuildCompleted(saved);
        } else {
            publisher.publishBuildCompleted(saved, stageExecutionId, repoName);
        }
        return saved;
    }

    public BuildJob getJobById(UUID id) {
        return repository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Build job not found: " + id));
    }
}
