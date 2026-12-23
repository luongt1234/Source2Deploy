package com.source2deploy.deploymentservice.infrastructure.persistence.entity;

import com.source2deploy.common.persistence.BaseJpaEntity;
import com.source2deploy.deploymentservice.domain.model.DeploymentStatus;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

// Group rows are managed by the release workflow, including its own timeout and cancellation rules.
@Entity
@org.hibernate.annotations.SQLRestriction("release_group_id IS NULL")
@Table(name = "deployments", indexes = {
        @Index(name = "idx_deployments_project_id", columnList = "project_id"),
        @Index(name = "idx_deployments_status", columnList = "status"),
        @Index(name = "idx_deployments_project_env", columnList = "project_id, environment")
})
@Getter
@Setter
@NoArgsConstructor
public class DeploymentJpaEntity extends BaseJpaEntity {

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "repository_url", nullable = false, length = 512)
    private String repositoryUrl;

    @Column(name = "branch", nullable = false, length = 100)
    private String branch;

    @Column(name = "commit_hash", length = 64)
    private String commitHash;

    @Column(name = "environment", nullable = false, length = 50)
    private String environment;

    @Column(name = "workflow_version", nullable = false)
    private int workflowVersion;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 50)
    private DeploymentStatus status;

    @Column(name = "live_url", length = 512)
    private String liveUrl;

    @Column(name = "source_snapshot_id")
    private UUID sourceSnapshotId;

    @Column(name = "source_storage_path", length = 512)
    private String sourceStoragePath;

    @Column(name = "analysis_job_id")
    private UUID analysisJobId;

    @Column(name = "build_tool", length = 50)
    private String buildTool;

    @Column(name = "dockerfile_path", length = 255)
    private String dockerfilePath;

    @Column(name = "container_port")
    private Integer containerPort;

    @Column(name = "build_plan_json", columnDefinition = "TEXT")
    private String buildPlanJson;

    @Column(name = "archive_checksum", length = 64)
    private String archiveChecksum;

    @Column(name = "archive_size")
    private Long archiveSize;

    @Column(name = "build_job_id")
    private UUID buildJobId;

    @Column(name = "image_repository", length = 255)
    private String imageRepository;

    @Column(name = "image_tag", length = 100)
    private String imageTag;

    @Column(name = "image_digest", length = 128)
    private String imageDigest;

    @Column(name = "ecs_cluster_arn", length = 512)
    private String ecsClusterArn;

    @Column(name = "target_group_arn", length = 512)
    private String targetGroupArn;

    @Column(name = "alb_dns_name", length = 512)
    private String albDnsName;

    @Column(name = "release_id")
    private UUID releaseId;

    @Column(name = "error_code", length = 100)
    private String errorCode;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "created_by", length = 128)
    private String createdBy;

    @OneToMany(mappedBy = "deployment", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.EAGER)
    @OrderBy("sequenceOrder ASC, attempt ASC, startedAt ASC")
    private List<DeploymentStageJpaEntity> stages = new ArrayList<>();

    public DeploymentJpaEntity(UUID id,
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
                               String createdBy,
                               Instant createdAt,
                               Instant updatedAt,
                               Long version) {
        super(id, createdAt, updatedAt, version);
        this.projectId = projectId;
        this.repositoryUrl = repositoryUrl;
        this.branch = branch;
        this.commitHash = commitHash;
        this.environment = environment;
        this.workflowVersion = workflowVersion;
        this.status = status;
        this.liveUrl = liveUrl;
        this.sourceSnapshotId = sourceSnapshotId;
        this.sourceStoragePath = sourceStoragePath;
        this.analysisJobId = analysisJobId;
        this.buildTool = buildTool;
        this.dockerfilePath = dockerfilePath;
        this.containerPort = containerPort;
        this.buildJobId = buildJobId;
        this.imageRepository = imageRepository;
        this.imageTag = imageTag;
        this.imageDigest = imageDigest;
        this.ecsClusterArn = ecsClusterArn;
        this.targetGroupArn = targetGroupArn;
        this.albDnsName = albDnsName;
        this.releaseId = releaseId;
        this.errorCode = errorCode;
        this.errorMessage = errorMessage;
        this.completedAt = completedAt;
        this.createdBy = createdBy;
    }
}
