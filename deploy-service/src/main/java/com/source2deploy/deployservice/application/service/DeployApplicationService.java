package com.source2deploy.deployservice.application.service;

import com.source2deploy.deployservice.application.port.output.DeployEventPublisherPort;
import com.source2deploy.deployservice.domain.model.ApplicationRelease;
import com.source2deploy.deployservice.domain.repository.ApplicationReleaseRepository;

import java.util.UUID;

public class DeployApplicationService {

    private final ApplicationReleaseRepository repository;
    private final DeployEventPublisherPort publisher;

    public DeployApplicationService(
            ApplicationReleaseRepository repository, DeployEventPublisherPort publisher) {
        this.repository = repository;
        this.publisher = publisher;
    }

    public ApplicationRelease deploy(
            UUID deploymentId,
            UUID projectId,
            String imageUrl,
            String clusterArn,
            String targetGroupArn,
            String albDns) {
        return deploy(
                UUID.randomUUID(),
                deploymentId,
                null,
                projectId,
                "production",
                imageUrl,
                clusterArn,
                targetGroupArn,
                albDns);
    }

    public ApplicationRelease deploy(
            UUID commandId,
            UUID deploymentId,
            UUID stageExecutionId,
            UUID projectId,
            String environment,
            String imageUrl,
            String clusterArn,
            String targetGroupArn,
            String albDns) {
        UUID releaseId = commandId != null ? commandId : UUID.randomUUID();
        String safeEnv =
                (environment == null || environment.isBlank()) ? "production" : environment.trim();
        ApplicationRelease saved =
                repository
                        .findById(releaseId)
                        .orElseGet(
                                () -> {
                                    ApplicationRelease release =
                                            ApplicationRelease.createWithId(
                                                    releaseId,
                                                    deploymentId,
                                                    projectId,
                                                    imageUrl,
                                                    clusterArn,
                                                    targetGroupArn);
                                    String liveUrl =
                                            "https://"
                                                    + (albDns != null && !albDns.isBlank()
                                                            ? albDns
                                                            : "app.source2deploy.io");
                                    release.activate(liveUrl);
                                    return repository.save(release);
                                });

        publisher.publishReleaseCompleted(saved, stageExecutionId, safeEnv);
        return saved;
    }

    public void rejectImage(
            UUID command,
            UUID deployment,
            UUID stage,
            UUID project,
            String environment,
            String cluster,
            String targetGroup) {
        var release =
                ApplicationRelease.createWithId(
                        command, deployment, project, "rejected", cluster, targetGroup);
        release.fail();
        publisher.publishReleaseFailed(
                release, stage, "IMAGE_REFERENCE_INVALID", "Unverified image reference");
    }

    public ApplicationRelease getById(UUID id) {
        return repository
                .findById(id)
                .orElseThrow(
                        () -> new IllegalArgumentException("Application release not found: " + id));
    }
}
