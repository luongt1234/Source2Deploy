package com.source2deploy.event.build;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.source2deploy.event.analysis.BuildPlanDto;
import com.source2deploy.event.manifest.ServiceDefinition;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import com.source2deploy.event.analysis.BuildPlanMode;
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
        String requestedBy,
        @JsonInclude(JsonInclude.Include.NON_NULL) BuildGroupRef group,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, String> imageInputs) {
    public BuildRequestedEvent(UUID buildJobId, UUID deploymentId, UUID stageExecutionId, UUID projectId,
                               UUID sourceSnapshotId, String repositoryUrl, String branch, String commitHash,
                               String storagePath, String dockerfilePath, String buildTool, BuildPlanDto buildPlan,
                               Instant requestedAt, String archiveChecksum, Long sizeBytes, Instant deadlineAt,
                               String requestedBy, BuildGroupRef group) {
        this(buildJobId, deploymentId, stageExecutionId, projectId, sourceSnapshotId, repositoryUrl, branch,
                commitHash, storagePath, dockerfilePath, buildTool, buildPlan, requestedAt, archiveChecksum,
                sizeBytes, deadlineAt, requestedBy, group, Map.of());
    }

    public BuildRequestedEvent {
        imageInputs = imageInputs == null ? Map.of() : Map.copyOf(imageInputs);
        if (!imageInputs.isEmpty() && (group == null || buildPlan == null
                || buildPlan.mode() != BuildPlanMode.EXISTING_DOCKERFILE))
            throw new IllegalArgumentException("Image inputs require a group Dockerfile");
        imageInputs.forEach((name, image) -> {
            ServiceDefinition.validateImageArgument(name);
            ServiceDefinition.validateImageReference(image);
        });
        if (group != null) {
            group.requireAttempt(buildJobId, deploymentId, stageExecutionId);
            Objects.requireNonNull(projectId, "projectId");
            Objects.requireNonNull(deadlineAt, "deadlineAt");
            if (!group.sourceSnapshotId().equals(sourceSnapshotId) || buildPlan == null
                    || !sourceSnapshotId.equals(buildPlan.sourceSnapshotId()))
                throw new IllegalArgumentException("Group and build plan must use the same snapshot");
            ServiceDefinition.validatePlan(buildPlan);
        }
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
            Instant requestedAt,
            String archiveChecksum,
            Long sizeBytes,
            Instant deadlineAt,
            String requestedBy) {
        this(buildJobId, deploymentId, stageExecutionId, projectId, sourceSnapshotId, repositoryUrl,
                branch, commitHash, storagePath, dockerfilePath, buildTool, buildPlan, requestedAt,
                archiveChecksum, sizeBytes, deadlineAt, requestedBy, null);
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
