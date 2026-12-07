package com.source2deploy.deploymentservice.presentation.response;

import com.source2deploy.deploymentservice.application.dto.DeploymentDto;
import com.source2deploy.deploymentservice.domain.model.DeploymentStatus;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record DeploymentResponse(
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
        List<DeploymentStageResponse> stages,
        Instant createdAt,
        Instant updatedAt
) {
    public static DeploymentResponse fromDto(DeploymentDto dto) {
        List<DeploymentStageResponse> stages = dto.stages().stream()
                .map(DeploymentStageResponse::fromDto)
                .toList();

        return new DeploymentResponse(
                dto.id(),
                dto.projectId(),
                dto.repositoryUrl(),
                dto.branch(),
                dto.commitHash(),
                dto.environment(),
                dto.workflowVersion(),
                dto.status(),
                dto.liveUrl(),
                dto.sourceSnapshotId(),
                dto.sourceStoragePath(),
                dto.analysisJobId(),
                dto.buildTool(),
                dto.dockerfilePath(),
                dto.containerPort(),
                dto.buildJobId(),
                dto.imageRepository(),
                dto.imageTag(),
                dto.imageDigest(),
                dto.ecsClusterArn(),
                dto.targetGroupArn(),
                dto.albDnsName(),
                dto.releaseId(),
                dto.errorCode(),
                dto.errorMessage(),
                dto.completedAt(),
                stages,
                dto.createdAt(),
                dto.updatedAt()
        );
    }
}
