package com.source2deploy.buildservice.application.service;

import com.source2deploy.buildservice.application.port.output.RegistryEventPublisherPort;
import com.source2deploy.buildservice.domain.model.ContainerImage;
import com.source2deploy.buildservice.domain.repository.ContainerImageRepository;

import java.util.UUID;

public class RegistryApplicationService {

    private final ContainerImageRepository repository;
    private final RegistryEventPublisherPort publisher;

    public RegistryApplicationService(
            ContainerImageRepository repository, RegistryEventPublisherPort publisher) {
        this.repository = repository;
        this.publisher = publisher;
    }

    public ContainerImage pushImage(
            UUID requestId, UUID deploymentId, UUID projectId, String repoName, String tag) {
        ContainerImage image = recordImage(requestId, deploymentId, projectId, repoName, tag);
        publisher.publishImagePushed(image);
        return image;
    }

    public ContainerImage recordImage(
            UUID requestId, UUID deploymentId, UUID projectId, String repoName, String tag) {
        return repository
                .findById(requestId)
                .orElseGet(
                        () -> {
                            // The foundation build worker simulates publishing. This value is not
                            // an ECR manifest digest.
                            String digest = "simulated:" + requestId;
                            String fullUrl =
                                    "123456789012.dkr.ecr.us-east-1.amazonaws.com/"
                                            + repoName
                                            + ":"
                                            + tag;
                            return repository.save(
                                    new ContainerImage(
                                            requestId,
                                            deploymentId,
                                            projectId,
                                            repoName,
                                            tag,
                                            digest,
                                            fullUrl,
                                            145000000L,
                                            null,
                                            null));
                        });
    }

    public ContainerImage getImageById(UUID id) {
        return repository
                .findById(id)
                .orElseThrow(
                        () ->
                                new com.source2deploy.common.exception.ResourceNotFoundException(
                                        "Container image", id));
    }
}
