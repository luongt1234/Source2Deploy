package com.source2deploy.event.build;

import com.source2deploy.event.analysis.BuildPlanDto;

import java.time.Instant;
import java.util.UUID;

public record BuildRequestedEvent(
        UUID buildJobId,
        UUID deploymentId,
        UUID stageExecutionId,
        UUID projectId,
        UUID sourceSnapshotId,
        String repositoryUrl,
        String branch,
        String commitHash,
        String storagePath,
        String dockerfilePath,
        String buildTool,
        BuildPlanDto buildPlan,
        Instant requestedAt,
        String archiveChecksum,
        Long sizeBytes,
        Instant deadlineAt,
        String requestedBy) {
    public BuildRequestedEvent(
            UUID buildJobId,
            UUID deploymentId,
            UUID stageExecutionId,
            UUID projectId,
            UUID sourceSnapshotId,
            String repositoryUrl,
            String branch,
            String commitHash,
            String storagePath,
            String dockerfilePath,
            String buildTool,
            BuildPlanDto buildPlan,
            Instant requestedAt,
            String archiveChecksum,
            Long sizeBytes,
            Instant deadlineAt) {
        this(
                buildJobId,
                deploymentId,
                stageExecutionId,
                projectId,
                sourceSnapshotId,
                repositoryUrl,
                branch,
                commitHash,
                storagePath,
                dockerfilePath,
                buildTool,
                buildPlan,
                requestedAt,
                archiveChecksum,
                sizeBytes,
                deadlineAt,
                null);
    }

    public BuildRequestedEvent(
            UUID buildJobId,
            UUID deploymentId,
            UUID stageExecutionId,
            UUID projectId,
            UUID sourceSnapshotId,
            String repositoryUrl,
            String branch,
            String commitHash,
            String storagePath,
            String dockerfilePath,
            String buildTool,
            BuildPlanDto buildPlan,
            Instant requestedAt) {
        this(
                buildJobId,
                deploymentId,
                stageExecutionId,
                projectId,
                sourceSnapshotId,
                repositoryUrl,
                branch,
                commitHash,
                storagePath,
                dockerfilePath,
                buildTool,
                buildPlan,
                requestedAt,
                null,
                null,
                null);
    }

    public BuildRequestedEvent(
            UUID buildJobId,
            UUID deploymentId,
            UUID stageExecutionId,
            UUID projectId,
            UUID sourceSnapshotId,
            String repositoryUrl,
            String branch,
            String commitHash,
            String storagePath,
            String dockerfilePath,
            String buildTool,
            Instant requestedAt) {
        this(
                buildJobId,
                deploymentId,
                stageExecutionId,
                projectId,
                sourceSnapshotId,
                repositoryUrl,
                branch,
                commitHash,
                storagePath,
                dockerfilePath,
                buildTool,
                null,
                requestedAt);
    }

    public BuildRequestedEvent(
            UUID buildJobId,
            UUID deploymentId,
            UUID projectId,
            String repositoryUrl,
            String branch,
            String commitHash,
            String dockerfilePath,
            String buildTool,
            Instant requestedAt) {
        this(
                buildJobId,
                deploymentId,
                null,
                projectId,
                null,
                repositoryUrl,
                branch,
                commitHash,
                null,
                dockerfilePath,
                buildTool,
                null,
                requestedAt);
    }
}
