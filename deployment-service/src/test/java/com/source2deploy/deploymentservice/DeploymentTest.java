package com.source2deploy.deploymentservice;

import com.source2deploy.deploymentservice.domain.model.Deployment;
import com.source2deploy.deploymentservice.domain.model.DeploymentStage;
import com.source2deploy.deploymentservice.domain.model.DeploymentStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DeploymentTest {

    @Test
    void shouldExecuteFullHappyPathAndCloseEachStageInOrder() {
        Instant t0 = Instant.parse("2026-12-01T10:00:00Z");
        UUID projectId = UUID.randomUUID();
        Deployment deployment = Deployment.create(
                projectId,
                "https://github.com/source2deploy/sample-app.git",
                "main",
                null,
                "staging",
                Deployment.WORKFLOW_VERSION_V2,
                "user-1",
                t0
        );

        assertEquals(DeploymentStatus.PENDING, deployment.getStatus());
        assertEquals("staging", deployment.getEnvironment());
        assertEquals(Deployment.WORKFLOW_VERSION_V2, deployment.getWorkflowVersion());

        DeploymentStage fetchStage = deployment.startSourceFetch(t0.plusSeconds(1), t0.plusSeconds(60));
        assertEquals(DeploymentStatus.FETCHING_SOURCE, deployment.getStatus());
        assertEquals(1, fetchStage.sequenceOrder());

        UUID snapshotId = UUID.randomUUID();
        DeploymentStage analysisStage = deployment.completeSourceFetch(
                fetchStage.stageExecutionId(), snapshotId, "deadbeef", "s3://bucket/snap.tar.gz",
                t0.plusSeconds(5), t0.plusSeconds(120));
        assertEquals(DeploymentStatus.ANALYZING, deployment.getStatus());
        assertEquals("deadbeef", deployment.getCommitHash());
        assertEquals(snapshotId, deployment.getSourceSnapshotId());
        assertEquals(DeploymentStage.STATUS_COMPLETED, deployment.getStages().get(0).status());
        assertNotNull(deployment.getStages().get(0).completedAt());

        UUID analysisJobId = UUID.randomUUID();
        DeploymentStage buildStage = deployment.completeAnalysis(
                analysisStage.stageExecutionId(), analysisJobId, "gradle", "docker/Dockerfile", 9090,
                t0.plusSeconds(10), t0.plusSeconds(300));
        assertEquals(DeploymentStatus.BUILDING, deployment.getStatus());
        assertEquals("gradle", deployment.getBuildTool());
        assertEquals("docker/Dockerfile", deployment.getDockerfilePath());
        assertEquals(9090, deployment.getContainerPort());

        UUID buildJobId = UUID.randomUUID();
        DeploymentStage infraStage = deployment.completeBuild(
                buildStage.stageExecutionId(), buildJobId, "source2deploy/" + projectId,
                "source2deploy/" + projectId + ":deadbee", "sha256:abc123",
                t0.plusSeconds(20), t0.plusSeconds(600));
        assertEquals(DeploymentStatus.PROVISIONING_INFRA, deployment.getStatus());
        assertEquals("sha256:abc123", deployment.getImageDigest());

        DeploymentStage deployStage = deployment.completeInfrastructure(
                infraStage.stageExecutionId(), "arn:cluster", "arn:tg", "app.example.com",
                t0.plusSeconds(30), t0.plusSeconds(900));
        assertEquals(DeploymentStatus.DEPLOYING, deployment.getStatus());

        UUID releaseId = UUID.randomUUID();
        deployment.completeRelease(deployStage.stageExecutionId(), releaseId, "https://app.example.com", t0.plusSeconds(40));

        assertEquals(DeploymentStatus.COMPLETED, deployment.getStatus());
        assertEquals(releaseId, deployment.getReleaseId());
        assertEquals("https://app.example.com", deployment.getLiveUrl());
        assertEquals(t0.plusSeconds(40), deployment.getCompletedAt());
        assertEquals(5, deployment.getStages().size());
        assertTrue(deployment.activeStage().isEmpty());
        assertTrue(deployment.getStages().stream().allMatch(s -> DeploymentStage.STATUS_COMPLETED.equals(s.status())));
    }

    @Test
    void shouldRejectSkippingStepsAndStaleExecutionId() {
        Instant t0 = Instant.parse("2026-12-01T10:00:00Z");
        Deployment deployment = Deployment.create(UUID.randomUUID(), "https://github.com/a/b", "main", "abc");
        DeploymentStage fetchStage = deployment.startSourceFetch(t0, t0.plusSeconds(60));

        // Stale / unknown execution ID
        assertThrows(IllegalStateException.class, () ->
                deployment.completeSourceFetch(UUID.randomUUID(), UUID.randomUUID(), "abc", "/p", t0, t0));

        // Skipping straight to build or complete
        assertThrows(IllegalStateException.class, () ->
                deployment.completeBuild(fetchStage.stageExecutionId(), UUID.randomUUID(), "repo", "tag", "digest", t0, t0));
        assertThrows(IllegalStateException.class, () ->
                deployment.completeRelease(fetchStage.stageExecutionId(), UUID.randomUUID(), "https://live", t0));
    }

    @Test
    void shouldFailStageAndRejectEventsAfterTerminal() {
        Instant t0 = Instant.parse("2026-12-01T10:00:00Z");
        Deployment deployment = Deployment.create(UUID.randomUUID(), "https://github.com/a/b", "main", "abc");
        DeploymentStage fetchStage = deployment.startSourceFetch(t0, t0.plusSeconds(60));

        deployment.failStage(fetchStage.stageExecutionId(), DeploymentStage.STAGE_SOURCE_FETCH,
                "GIT_AUTH_FAILED", "Repository authentication failed", t0.plusSeconds(5));

        assertEquals(DeploymentStatus.FAILED, deployment.getStatus());
        assertEquals("GIT_AUTH_FAILED", deployment.getErrorCode());
        assertEquals(DeploymentStage.STATUS_FAILED, deployment.getStages().get(0).status());

        assertThrows(IllegalStateException.class, () ->
                deployment.completeSourceFetch(fetchStage.stageExecutionId(), UUID.randomUUID(), "abc", "/p", t0.plusSeconds(6), t0));
        assertThrows(IllegalStateException.class, deployment::cancel);
    }

    @Test
    void shouldReadHistoricalV1DeploymentWithPushingImageStatus() {
        Instant t0 = Instant.parse("2026-12-01T09:00:00Z");
        DeploymentStage v1Stage = new DeploymentStage(
                UUID.randomUUID(), "CONTAINER_BUILD", "IN_PROGRESS", t0, null, null);
        Deployment legacy = new Deployment(
                UUID.randomUUID(), UUID.randomUUID(), "https://github.com/a/b", "main", "abc",
                DeploymentStatus.PUSHING_IMAGE, null, List.of(v1Stage), t0, t0, 1L);

        assertEquals(Deployment.WORKFLOW_VERSION_V1, legacy.getWorkflowVersion());
        assertEquals("production", legacy.getEnvironment());

        DeploymentStage next = legacy.completeBuild(
                v1Stage.stageExecutionId(), UUID.randomUUID(), "repo", "tag", "sha256:v1", t0.plusSeconds(5), null);
        assertEquals(DeploymentStatus.PROVISIONING_INFRA, legacy.getStatus());
        assertEquals(DeploymentStage.STAGE_INFRASTRUCTURE_PROVISIONING, next.stageName());
    }
}
