package com.source2deploy.deployservice;

import static org.junit.jupiter.api.Assertions.*;

import com.source2deploy.deployservice.domain.model.ApplicationRelease;
import com.source2deploy.deployservice.domain.model.ReleaseStatus;

import org.junit.jupiter.api.Test;

import java.util.UUID;

class DeployTest {
    @Test
    void onlyVerifiedRegistryAndDigestCanRollOut() {
        var service =
                org.mockito.Mockito.mock(
                        com.source2deploy.deployservice.application.service.DeployApplicationService
                                .class);
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
        var listener =
                new com.source2deploy.deployservice.infrastructure.messaging.consumer
                        .InfrastructureReadyConsumer(service, mapper);
        org.springframework.test.util.ReflectionTestUtils.setField(
                listener, "registry", "https://ecr.test");
        String hash = "sha256:" + "a".repeat(64);
        UUID id = UUID.randomUUID();
        for (String url :
                java.util.List.of(
                        "ecr.test/app@" + hash,
                        "other.test/app@" + hash,
                        "ecr.test/app:latest",
                        "ecr.test/app@sha256:" + "b".repeat(64))) {
            var cmd =
                    new com.source2deploy.event.deploy.ApplicationDeployRequestedEvent(
                            id,
                            id,
                            id,
                            id,
                            "test",
                            url,
                            hash,
                            "cluster",
                            "group",
                            "dns",
                            8080,
                            java.util.Map.of(),
                            java.time.Instant.now());
            listener.handleApplicationDeployRequested(
                    com.source2deploy.event.DomainEvent.of(
                            "ApplicationDeployRequestedEvent", id, id, cmd));
        }
        org.mockito.Mockito.verify(service)
                .deploy(id, id, id, id, "test", "ecr.test/app@" + hash, "cluster", "group", "dns");
        org.mockito.Mockito.verify(service, org.mockito.Mockito.times(3))
                .rejectImage(id, id, id, id, "test", "cluster", "group");
    }

    @Test
    void shouldCreateAndActivateRelease() {
        UUID deploymentId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();

        ApplicationRelease release =
                ApplicationRelease.create(
                        deploymentId,
                        projectId,
                        "123.ecr.aws/app:v1",
                        "arn:aws:ecs:cluster/1",
                        "arn:aws:tg/1");

        assertEquals(ReleaseStatus.DEPLOYING, release.getReleaseStatus());

        release.activate("https://app.source2deploy.io");
        assertEquals(ReleaseStatus.ACTIVE, release.getReleaseStatus());
        assertEquals("https://app.source2deploy.io", release.getLiveUrl());
    }
}
