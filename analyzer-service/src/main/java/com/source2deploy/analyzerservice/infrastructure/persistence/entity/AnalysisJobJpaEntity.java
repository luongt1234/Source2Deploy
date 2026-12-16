package com.source2deploy.analyzerservice.infrastructure.persistence.entity;

import com.source2deploy.common.persistence.BaseJpaEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "analysis_jobs", indexes = {
        @Index(name = "idx_analysis_jobs_deployment_id", columnList = "deployment_id"),
        @Index(name = "idx_analysis_jobs_project_id", columnList = "project_id"),
        @Index(name = "idx_analysis_jobs_snapshot_id", columnList = "source_snapshot_id"),
        @Index(name = "idx_analysis_jobs_status_lease", columnList = "status, lease_expires_at")
})
@Getter
@Setter
@NoArgsConstructor
public class AnalysisJobJpaEntity extends BaseJpaEntity {

    @Column(name = "deployment_id")
    private UUID deploymentId;

    @Column(name = "project_id", nullable = false)
    private UUID projectId;

    @Column(name = "source_type", nullable = false, length = 30)
    private String sourceType = "PIPELINE";

    @Column(name = "stage_execution_id")
    private UUID stageExecutionId;

    @Column(name = "source_snapshot_id")
    private UUID sourceSnapshotId;

    @Column(name = "repository_url", length = 512)
    private String repositoryUrl;

    @Column(name = "branch", length = 120)
    private String branch;

    @Column(name = "commit_hash", length = 64)
    private String commitHash;

    @Column(name = "storage_path", length = 512)
    private String storagePath;

    @Column(name = "requested_app_root", length = 255)
    private String requestedAppRoot;

    @Column(name = "status", nullable = false, length = 50)
    private String status;

    @Column(name = "detected_language", length = 100)
    private String detectedLanguage;

    @Column(name = "detected_framework", length = 100)
    private String detectedFramework;

    @Column(name = "runtime_version", length = 50)
    private String runtimeVersion;

    @Column(name = "build_tool", length = 50)
    private String buildTool;

    @Column(name = "port")
    private Integer port;

    @Column(name = "dockerfile_path", length = 255)
    private String dockerfilePath;

    @Column(name = "app_root", length = 255)
    private String appRoot;

    @Column(name = "confidence_score")
    private Integer confidenceScore;

    @Column(name = "build_plan_json", columnDefinition = "TEXT")
    private String buildPlanJson;

    @Column(name = "signals_json", columnDefinition = "TEXT")
    private String signalsJson;

    @Column(name = "warnings_json", columnDefinition = "TEXT")
    private String warningsJson;

    @Column(name = "candidates_json", columnDefinition = "TEXT")
    private String candidatesJson;

    @Column(name = "error_code", length = 100)
    private String errorCode;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "owner_id", length = 128)
    private String ownerId;

    @Column(name = "lease_expires_at")
    private Instant leaseExpiresAt;

    @Column(name = "claim_token")
    private UUID claimToken;

    @Column(name = "terminal_event_id")
    private UUID terminalEventId;

    @Column(name = "completed_at")
    private Instant completedAt;

    public AnalysisJobJpaEntity(UUID id, UUID deploymentId, UUID projectId, String status,
                                String detectedLanguage, String detectedFramework, String runtimeVersion,
                                String buildTool, Integer port, String dockerfilePath,
                                Instant createdAt, Instant updatedAt, Long version) {
        super(id, createdAt, updatedAt, version);
        this.deploymentId = deploymentId;
        this.projectId = projectId;
        this.status = status;
        this.detectedLanguage = detectedLanguage;
        this.detectedFramework = detectedFramework;
        this.runtimeVersion = runtimeVersion;
        this.buildTool = buildTool;
        this.port = port;
        this.dockerfilePath = dockerfilePath;
    }
}
