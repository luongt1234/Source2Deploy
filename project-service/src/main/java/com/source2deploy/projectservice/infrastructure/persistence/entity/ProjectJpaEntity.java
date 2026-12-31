package com.source2deploy.projectservice.infrastructure.persistence.entity;

import com.source2deploy.common.persistence.BaseJpaEntity;
import com.source2deploy.projectservice.domain.model.ProjectStatus;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "projects", indexes = {
        @Index(name = "idx_projects_repository_url", columnList = "repository_url"),
        @Index(name = "idx_projects_status", columnList = "status"),
        @Index(name = "idx_projects_owner_status", columnList = "owner_subject, status, created_at")
})
@Getter
@Setter
@NoArgsConstructor
public class ProjectJpaEntity extends BaseJpaEntity {

    @Column(name = "owner_subject", nullable = false, length = 128)
    private String ownerSubject;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "description", length = 1000)
    private String description;

    @Column(name = "repository_url", nullable = false, length = 512)
    private String repositoryUrl;

    @Column(name = "default_branch", nullable = false, length = 100)
    private String defaultBranch;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 50)
    private ProjectStatus status;

    @Column(name = "github_connection_id")
    private UUID githubConnectionId;

    public ProjectJpaEntity(UUID id, String ownerSubject, String name, String description,
                            String repositoryUrl, String defaultBranch, ProjectStatus status,
                            UUID githubConnectionId, Instant createdAt, Instant updatedAt, Long version) {
        super(id, createdAt, updatedAt, version);
        this.ownerSubject = ownerSubject;
        this.name = name;
        this.description = description;
        this.repositoryUrl = repositoryUrl;
        this.defaultBranch = defaultBranch;
        this.status = status;
        this.githubConnectionId = githubConnectionId;
    }
}
