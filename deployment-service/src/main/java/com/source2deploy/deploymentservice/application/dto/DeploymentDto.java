package com.source2deploy.deploymentservice.application.dto;

import com.source2deploy.deploymentservice.domain.model.Deployment;
import com.source2deploy.deploymentservice.domain.model.DeploymentStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record DeploymentDto(
        UUID id,
        UUID projectId,
        String repositoryUrl,
        String branch,
        String commitHash,
        String environment,
        int workflowVersion,
        DeploymentStatus status,
        String liveUrl,
        UUID sourceSnapshotId,
        String sourceStoragePath,
        UUID analysisJobId,
        String buildTool,
        String dockerfilePath,
        Integer containerPort,
        UUID buildJobId,
        String imageRepository,
        String imageTag,
        String imageDigest,
        String ecsClusterArn,
        String targetGroupArn,
        String albDnsName,
        UUID releaseId,
        String errorCode,
        String errorMessage,
        Instant completedAt,
        List<DeploymentStageDto> stages,
        Instant createdAt,
        Instant updatedAt
) {
    public static DeploymentDto fromDomain(Deployment deployment) {
        List<DeploymentStageDto> stages = deployment.getStages().stream()
                .map(DeploymentStageDto::fromDomain)
                .toList();

        return new DeploymentDto(
                deployment.getId(),
                deployment.getProjectId(),
                deployment.getRepositoryUrl(),
                deployment.getBranch(),
                deployment.getCommitHash(),
                deployment.getEnvironment(),
                deployment.getWorkflowVersion(),
                deployment.getStatus(),
                deployment.getLiveUrl(),
                deployment.getSourceSnapshotId(),
                deployment.getSourceStoragePath(),
                deployment.getAnalysisJobId(),
                deployment.getBuildTool(),
                deployment.getDockerfilePath(),
                deployment.getContainerPort(),
                deployment.getBuildJobId(),
                deployment.getImageRepository(),
                deployment.getImageTag(),
                deployment.getImageDigest(),
                deployment.getEcsClusterArn(),
                deployment.getTargetGroupArn(),
                deployment.getAlbDnsName(),
                deployment.getReleaseId(),
                deployment.getErrorCode(),
                deployment.getErrorMessage(),
                deployment.getCompletedAt(),
                stages,
                deployment.getCreatedAt(),
                deployment.getUpdatedAt()
        );
    }
}
