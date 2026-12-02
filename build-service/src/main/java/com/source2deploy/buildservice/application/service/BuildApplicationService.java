package com.source2deploy.buildservice.application.service;

import com.source2deploy.buildservice.application.port.output.BuildEventPublisherPort;
import com.source2deploy.buildservice.domain.model.BuildJob;
import com.source2deploy.buildservice.domain.repository.BuildJobRepository;

import com.source2deploy.buildservice.application.port.output.RegistryEventPublisherPort;
import com.source2deploy.buildservice.domain.model.ContainerImage;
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
        // The Kafka request supplies a stable ID so a replay reuses the committed build and image.
        BuildJob saved = transactions.execute(status -> repository.findById(buildId).orElseGet(() -> {
            BuildJob job = BuildJob.create(buildId, deploymentId, projectId);
            job.startBuilding();
            String tag = commitHash != null && commitHash.length() >= 7 ? commitHash.substring(0, 7) : "latest";
            String repoName = "source2deploy/" + projectId;
            ContainerImage image = registry.recordImage(buildId, deploymentId, projectId, repoName, tag);
            job.succeed(repoName + ":" + tag, image.getImageDigest(), 12500L, "Simulated build and push");
            return repository.save(job);
        }));

        imageEvents.publishImagePushed(registry.getImageById(buildId));
        publisher.publishBuildCompleted(saved);
        return saved;
    }

    public BuildJob getJobById(UUID id) {
        return repository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Build job not found: " + id));
    }
}
