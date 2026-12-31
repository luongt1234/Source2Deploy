package com.source2deploy.projectservice.domain.model;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Pure Java Domain Entity - Project aggregate root.
 * Free of JPA, Spring or infrastructure dependencies.
 */
public class Project {

    private final UUID id;
    private final String ownerSubject;
    private String name;
    private String description;
    private String repositoryUrl;
    private String defaultBranch;
    private ProjectStatus status;
    private UUID githubConnectionId;
    private final Instant createdAt;
    private Instant updatedAt;
    private Long version;

    public Project(UUID id, String ownerSubject, String name, String description,
                   String repositoryUrl, String defaultBranch, ProjectStatus status,
                   UUID githubConnectionId, Instant createdAt, Instant updatedAt, Long version) {
        this.id = Objects.requireNonNull(id, "Project ID must not be null");
        this.ownerSubject = validateOwner(ownerSubject);
        this.name = validateName(name);
        this.description = normalizeDescription(description);
        this.repositoryUrl = validateUrl(repositoryUrl);
        this.defaultBranch = normalizeBranch(defaultBranch);
        this.status = status != null ? status : ProjectStatus.ACTIVE;
        this.githubConnectionId = githubConnectionId;
        this.createdAt = createdAt != null ? createdAt : Instant.now();
        this.updatedAt = updatedAt != null ? updatedAt : this.createdAt;
        this.version = version != null ? version : 0L;
    }

    /** Convenience constructor preserving compatibility with existing unit tests. */
    public Project(UUID id, String name, String repositoryUrl, String defaultBranch,
                   ProjectStatus status, UUID githubConnectionId, Instant createdAt,
                   Instant updatedAt, Long version) {
        this(id, "legacy-system", name, null, repositoryUrl, defaultBranch, status,
                githubConnectionId, createdAt, updatedAt, version);
    }

    public static Project create(String ownerSubject, String name, String description,
                                 String repositoryUrl, String defaultBranch, UUID githubConnectionId) {
        Instant now = Instant.now();
        return new Project(
                UUID.randomUUID(),
                ownerSubject,
                name,
                description,
                repositoryUrl,
                defaultBranch,
                ProjectStatus.ACTIVE,
                githubConnectionId,
                now,
                now,
                0L
        );
    }

    public static Project create(String name, String repositoryUrl, String defaultBranch, UUID githubConnectionId) {
        return create("legacy-system", name, null, repositoryUrl, defaultBranch, githubConnectionId);
    }

    private static String validateOwner(String owner) {
        if (owner == null || owner.isBlank() || owner.trim().length() > 128) {
            throw new IllegalArgumentException("Project ownerSubject must be between 1 and 128 characters");
        }
        return owner.trim();
    }

    private static String validateName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Project name cannot be empty");
        }
        String trimmed = name.trim();
        if (trimmed.length() < 2 || trimmed.length() > 100) {
            throw new IllegalArgumentException("Project name must be between 2 and 100 characters");
        }
        return trimmed;
    }

    private static String normalizeDescription(String description) {
        if (description == null || description.isBlank()) {
            return null;
        }
        String trimmed = description.trim();
        if (trimmed.length() > 1000) {
            throw new IllegalArgumentException("Project description must not exceed 1000 characters");
        }
        return trimmed;
    }

    private static String validateUrl(String url) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("Repository URL cannot be empty");
        }
        String trimmed = url.trim();
        if (trimmed.length() > 512
                || (!trimmed.startsWith("https://github.com/") && !trimmed.startsWith("git@github.com:"))) {
            throw new IllegalArgumentException("Invalid GitHub repository URL: " + url);
        }
        return trimmed;
    }

    private static String normalizeBranch(String branch) {
        if (branch == null || branch.isBlank()) {
            return "main";
        }
        String trimmed = branch.trim();
        if (trimmed.length() > 100 || trimmed.startsWith("-") || trimmed.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid defaultBranch");
        }
        return trimmed;
    }

    public void updateDetails(String newName, String newDescription, String newDefaultBranch) {
        if (newName != null) {
            this.name = validateName(newName);
        }
        if (newDescription != null) {
            this.description = normalizeDescription(newDescription);
        }
        if (newDefaultBranch != null && !newDefaultBranch.isBlank()) {
            this.defaultBranch = normalizeBranch(newDefaultBranch);
        }
        this.updatedAt = Instant.now();
    }

    public void updateDetails(String newName, String newDefaultBranch) {
        updateDetails(newName, null, newDefaultBranch);
    }

    public boolean archive() {
        if (this.status == ProjectStatus.ARCHIVED) {
            return false;
        }
        this.status = ProjectStatus.ARCHIVED;
        this.updatedAt = Instant.now();
        return true;
    }

    public boolean isArchived() {
        return this.status == ProjectStatus.ARCHIVED;
    }

    public boolean isOwnedBy(String subject) {
        return subject != null && ownerSubject.equals(subject.trim());
    }

    // Getters
    public UUID getId() { return id; }
    public String getOwnerSubject() { return ownerSubject; }
    public String getName() { return name; }
    public String getDescription() { return description; }
    public String getRepositoryUrl() { return repositoryUrl; }
    public String getDefaultBranch() { return defaultBranch; }
    public ProjectStatus getStatus() { return status; }
    public UUID getGithubConnectionId() { return githubConnectionId; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Long getVersion() { return version; }
}
