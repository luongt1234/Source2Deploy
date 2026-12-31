package com.source2deploy.projectservice.application.service;

import com.source2deploy.common.exception.ConflictException;
import com.source2deploy.common.exception.ForbiddenException;
import com.source2deploy.common.exception.ResourceNotFoundException;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.project.ProjectGrantChangedEvent;
import com.source2deploy.projectservice.domain.exception.ProjectMessageCode;
import com.source2deploy.projectservice.domain.exception.ProjectNotFoundException;
import com.source2deploy.projectservice.infrastructure.messaging.outbox.ProjectOutboxStore;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Manages multiple Git repository sources and independent per-repository environment grants per project,
 * enforcing project ownership/status rules and emitting monotonic outbox events for deployment-service sync.
 */
@Service
@Transactional
public class ProjectRepositoryCatalog {

    private final JdbcTemplate db;
    private final ProjectOutboxStore outbox;

    public ProjectRepositoryCatalog(JdbcTemplate db, ProjectOutboxStore outbox) {
        this.db = db;
        this.outbox = outbox;
    }

    public record RepositorySource(
            UUID id,
            UUID projectId,
            String sourceKey,
            String repositoryUrl,
            String defaultBranch,
            UUID githubConnectionId,
            Instant createdAt
    ) {}

    public record RepositoryGrant(
            UUID projectId,
            String sourceKey,
            String environment,
            String principal,
            Instant grantedAt
    ) {}

    private record ProjectMeta(UUID id, String ownerSubject, String status, String primaryRepositoryUrl) {}

    private record RepoMeta(String sourceKey, String repositoryUrl) {}

    /**
     * Registers the primary repository when a project is created and grants default environment access to its owner.
     */
    public void initializePrimaryRepository(UUID projectId, String requestedSourceKey, String repositoryUrl,
                                            String defaultBranch, UUID githubConnectionId,
                                            String ownerSubject, List<String> defaultGrantEnvironments) {
        String key = (requestedSourceKey == null || requestedSourceKey.isBlank())
                ? "primary" : validateKey(requestedSourceKey);
        String url = validateUrl(repositoryUrl);
        String branch = (defaultBranch == null || defaultBranch.isBlank()) ? "main" : validateBranch(defaultBranch);
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO project_repositories (id, project_id, source_key, repository_url, default_branch, github_connection_id)
                VALUES (?, ?, ?, ?, ?, ?)
                """, id, projectId, key, url, branch, githubConnectionId);
        if (defaultGrantEnvironments != null && ownerSubject != null && !ownerSubject.isBlank()) {
            for (String rawEnv : defaultGrantEnvironments) {
                if (rawEnv == null || rawEnv.isBlank()) {
                    continue;
                }
                applyGrantInternal(projectId, key, url, validateEnvironment(rawEnv.trim()), validatePrincipal(ownerSubject));
            }
        }
    }

    /** Keeps the primary repository's defaultBranch in sync when the project's defaultBranch is updated. */
    public void syncPrimaryBranch(UUID projectId, String primaryRepositoryUrl, String newDefaultBranch) {
        if (newDefaultBranch == null || newDefaultBranch.isBlank()) {
            return;
        }
        db.update("""
                UPDATE project_repositories
                SET default_branch = ?
                WHERE project_id = ? AND repository_url = ?
                """, validateBranch(newDefaultBranch), projectId, primaryRepositoryUrl);
    }

    public RepositorySource register(UUID projectId, String sourceKey, String repositoryUrl,
                                     String defaultBranch, UUID githubConnectionId,
                                     String actorSubject, boolean actorAdmin) {
        ProjectMeta project = requireOwnerOrAdmin(projectId, actorSubject, actorAdmin);
        requireActive(project);
        String key = validateKey(sourceKey);
        String url = validateUrl(repositoryUrl);
        String branch = (defaultBranch == null || defaultBranch.isBlank()) ? "main" : validateBranch(defaultBranch);
        UUID id = UUID.randomUUID();
        try {
            db.update("""
                    INSERT INTO project_repositories (id, project_id, source_key, repository_url, default_branch, github_connection_id)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """, id, projectId, key, url, branch, githubConnectionId);
        } catch (DataIntegrityViolationException conflict) {
            throw new ConflictException(ProjectMessageCode.REPOSITORY_CONFLICT);
        }
        return db.queryForObject("""
                SELECT id, project_id, source_key, repository_url, default_branch, github_connection_id, created_at
                FROM project_repositories WHERE id = ?
                """, (rs, i) -> new RepositorySource(
                rs.getObject(1, UUID.class),
                rs.getObject(2, UUID.class),
                rs.getString(3),
                rs.getString(4),
                rs.getString(5),
                rs.getObject(6, UUID.class),
                rs.getTimestamp(7).toInstant()), id);
    }

    @Transactional(readOnly = true)
    public List<RepositorySource> list(UUID projectId, String actorSubject, boolean actorAdmin) {
        requireViewer(projectId, actorSubject, actorAdmin);
        return db.query("""
                SELECT id, project_id, source_key, repository_url, default_branch, github_connection_id, created_at
                FROM project_repositories WHERE project_id = ? ORDER BY source_key
                """, (rs, i) -> new RepositorySource(
                rs.getObject(1, UUID.class),
                rs.getObject(2, UUID.class),
                rs.getString(3),
                rs.getString(4),
                rs.getString(5),
                rs.getObject(6, UUID.class),
                rs.getTimestamp(7).toInstant()), projectId);
    }

    public void deleteRepository(UUID projectId, String sourceKey, String actorSubject, boolean actorAdmin) {
        ProjectMeta project = requireOwnerOrAdmin(projectId, actorSubject, actorAdmin);
        requireActive(project);
        String key = validateKey(sourceKey);
        RepoMeta repo = requireRepository(projectId, key);

        Integer totalRepos = db.queryForObject(
                "SELECT count(*) FROM project_repositories WHERE project_id = ?", Integer.class, projectId);
        if (project.primaryRepositoryUrl().equals(repo.repositoryUrl()) || (totalRepos != null && totalRepos <= 1)) {
            throw new ConflictException(ProjectMessageCode.PRIMARY_REPOSITORY_PROTECTED);
        }

        List<RepositoryGrant> activeGrants = db.query("""
                SELECT project_id, source_key, environment, principal, granted_at
                FROM project_repository_grants
                WHERE project_id = ? AND source_key = ?
                ORDER BY environment, principal
                """, (rs, i) -> new RepositoryGrant(
                rs.getObject(1, UUID.class),
                rs.getString(2),
                rs.getString(3),
                rs.getString(4),
                rs.getTimestamp(5).toInstant()), projectId, key);

        for (RepositoryGrant g : activeGrants) {
            revokeGrantInternal(projectId, key, repo.repositoryUrl(), g.environment(), g.principal());
        }

        db.update("DELETE FROM project_repositories WHERE project_id = ? AND source_key = ?", projectId, key);
    }

    public RepositoryGrant grant(UUID projectId, String sourceKey, String environment, String principal,
                                 String actorSubject, boolean actorAdmin) {
        ProjectMeta project = requireOwnerOrAdmin(projectId, actorSubject, actorAdmin);
        requireActive(project);
        String key = validateKey(sourceKey);
        RepoMeta repo = requireRepository(projectId, key);
        String env = validateEnvironment(environment);
        String subject = validatePrincipal(principal);
        return applyGrantInternal(projectId, key, repo.repositoryUrl(), env, subject);
    }

    @Transactional(readOnly = true)
    public List<RepositoryGrant> listGrants(UUID projectId, String sourceKey, String actorSubject, boolean actorAdmin) {
        requireOwnerOrAdmin(projectId, actorSubject, actorAdmin);
        String key = validateKey(sourceKey);
        requireRepository(projectId, key);
        return db.query("""
                SELECT project_id, source_key, environment, principal, granted_at
                FROM project_repository_grants WHERE project_id = ? AND source_key = ?
                ORDER BY environment, principal
                """, (rs, i) -> new RepositoryGrant(
                rs.getObject(1, UUID.class),
                rs.getString(2),
                rs.getString(3),
                rs.getString(4),
                rs.getTimestamp(5).toInstant()), projectId, key);
    }

    public void revokeGrant(UUID projectId, String sourceKey, String environment, String principal,
                            String actorSubject, boolean actorAdmin) {
        requireOwnerOrAdmin(projectId, actorSubject, actorAdmin);
        String key = validateKey(sourceKey);
        RepoMeta repo = requireRepository(projectId, key);
        revokeGrantInternal(projectId, key, repo.repositoryUrl(),
                validateEnvironment(environment), validatePrincipal(principal));
    }

    /**
     * Re-emits monotonic ProjectGrantChangedEvent outbox entries for all active grants and revoked ledger entries
     * of a project to reconcile downstream deployment-service state after upgrades or drift.
     */
    public int resyncGrants(UUID projectId, String actorSubject, boolean actorAdmin) {
        requireOwnerOrAdmin(projectId, actorSubject, actorAdmin);
        record ActiveRow(String sourceKey, String repositoryUrl, String environment, String principal) {}
        List<ActiveRow> activeGrants = db.query("""
                SELECT g.source_key, r.repository_url, g.environment, g.principal
                FROM project_repository_grants g
                JOIN project_repositories r
                  ON r.project_id = g.project_id AND r.source_key = g.source_key
                WHERE g.project_id = ?
                ORDER BY g.source_key, g.environment, g.principal
                """, (rs, i) -> new ActiveRow(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)), projectId);

        int queued = 0;
        for (ActiveRow row : activeGrants) {
            long revision = nextLedgerRevision(projectId, row.repositoryUrl(), row.environment(), row.principal(), true);
            enqueueGrantEvent(projectId, row.sourceKey(), row.repositoryUrl(), row.environment(), row.principal(),
                    ProjectGrantChangedEvent.Action.GRANTED, revision);
            queued++;
        }

        record RevokedRow(String repositoryUrl, String environment, String principal) {}
        List<RevokedRow> revokedEntries = db.query("""
                SELECT repository_url, environment, principal
                FROM project_grant_ledger
                WHERE project_id = ? AND active = false
                ORDER BY repository_url, environment, principal
                """, (rs, i) -> new RevokedRow(rs.getString(1), rs.getString(2), rs.getString(3)), projectId);

        for (RevokedRow row : revokedEntries) {
            long revision = nextLedgerRevision(projectId, row.repositoryUrl(), row.environment(), row.principal(), false);
            enqueueGrantEvent(projectId, "resync", row.repositoryUrl(), row.environment(), row.principal(),
                    ProjectGrantChangedEvent.Action.REVOKED, revision);
            queued++;
        }
        return queued;
    }

    /** Revokes every active grant across all repositories of a project (used when archiving a project). */
    public void revokeAllGrantsForProject(UUID projectId) {
        record ActiveGrantRow(String sourceKey, String repositoryUrl, String environment, String principal) {}
        List<ActiveGrantRow> grants = db.query("""
                SELECT g.source_key, r.repository_url, g.environment, g.principal
                FROM project_repository_grants g
                JOIN project_repositories r
                  ON r.project_id = g.project_id AND r.source_key = g.source_key
                WHERE g.project_id = ?
                ORDER BY g.source_key, g.environment, g.principal
                """, (rs, i) -> new ActiveGrantRow(
                rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)), projectId);

        for (ActiveGrantRow row : grants) {
            revokeGrantInternal(projectId, row.sourceKey(), row.repositoryUrl(), row.environment(), row.principal());
        }
    }

    @Transactional(readOnly = true)
    public boolean hasAnyGrant(UUID projectId, String principal) {
        if (principal == null || principal.isBlank()) {
            return false;
        }
        Integer count = db.queryForObject("""
                SELECT count(*) FROM project_repository_grants
                WHERE project_id = ? AND principal = ?
                """, Integer.class, projectId, principal.trim());
        return count != null && count > 0;
    }

    @Transactional(readOnly = true)
    public boolean hasAccessToAll(UUID projectId, String environment, String principal, List<String> sourceKeys) {
        if (sourceKeys == null || sourceKeys.isEmpty()) return false;
        var distinct = sourceKeys.stream().distinct().toList();
        for (String key : distinct) {
            Integer count = db.queryForObject("""
                    SELECT count(*) FROM project_repository_grants
                    WHERE project_id = ? AND source_key = ? AND environment = ? AND principal = ?
                    """, Integer.class, projectId, key, environment, principal);
            if (count == null || count == 0) return false;
        }
        return true;
    }

    private RepositoryGrant applyGrantInternal(UUID projectId, String sourceKey, String repositoryUrl,
                                               String environment, String principal) {
        int inserted = db.update("""
                INSERT INTO project_repository_grants (project_id, source_key, environment, principal)
                VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING
                """, projectId, sourceKey, environment, principal);

        if (inserted > 0) {
            long revision = nextLedgerRevision(projectId, repositoryUrl, environment, principal, true);
            enqueueGrantEvent(projectId, sourceKey, repositoryUrl, environment, principal,
                    ProjectGrantChangedEvent.Action.GRANTED, revision);
        }

        return db.queryForObject("""
                SELECT project_id, source_key, environment, principal, granted_at
                FROM project_repository_grants
                WHERE project_id = ? AND source_key = ? AND environment = ? AND principal = ?
                """, (rs, i) -> new RepositoryGrant(
                rs.getObject(1, UUID.class),
                rs.getString(2),
                rs.getString(3),
                rs.getString(4),
                rs.getTimestamp(5).toInstant()), projectId, sourceKey, environment, principal);
    }

    private void revokeGrantInternal(UUID projectId, String sourceKey, String repositoryUrl,
                                     String environment, String principal) {
        int deleted = db.update("""
                DELETE FROM project_repository_grants
                WHERE project_id = ? AND source_key = ? AND environment = ? AND principal = ?
                """, projectId, sourceKey, environment, principal);

        if (deleted > 0) {
            long revision = nextLedgerRevision(projectId, repositoryUrl, environment, principal, false);
            enqueueGrantEvent(projectId, sourceKey, repositoryUrl, environment, principal,
                    ProjectGrantChangedEvent.Action.REVOKED, revision);
        }
    }

    private long nextLedgerRevision(UUID projectId, String repositoryUrl, String environment,
                                    String principal, boolean active) {
        Long revision = db.queryForObject("""
                INSERT INTO project_grant_ledger (project_id, repository_url, environment, principal, revision, active, updated_at)
                VALUES (?, ?, ?, ?, 1, ?, now())
                ON CONFLICT (project_id, repository_url, environment, principal)
                DO UPDATE SET revision = project_grant_ledger.revision + 1,
                              active = EXCLUDED.active,
                              updated_at = now()
                RETURNING revision
                """, Long.class, projectId, repositoryUrl, environment, principal, active);
        if (revision == null) {
            throw new IllegalStateException("Failed to allocate grant ledger revision");
        }
        return revision;
    }

    private void enqueueGrantEvent(UUID projectId, String sourceKey, String repositoryUrl,
                                   String environment, String principal,
                                   ProjectGrantChangedEvent.Action action, long revision) {
        var payload = new ProjectGrantChangedEvent(
                projectId, sourceKey, repositoryUrl, environment, principal, action, revision, Instant.now());
        var envelope = DomainEvent.of("ProjectGrantChangedEvent", projectId, projectId, payload);
        outbox.enqueue(KafkaTopics.PROJECT_EVENTS, projectId.toString(), envelope);
    }

    private ProjectMeta requireProjectMeta(UUID projectId) {
        List<ProjectMeta> rows = db.query("""
                SELECT id, owner_subject, status, repository_url
                FROM projects WHERE id = ?
                """, (rs, i) -> new ProjectMeta(
                rs.getObject(1, UUID.class),
                rs.getString(2),
                rs.getString(3),
                rs.getString(4)), projectId);
        if (rows.isEmpty()) {
            throw new ProjectNotFoundException(projectId);
        }
        return rows.getFirst();
    }

    private ProjectMeta requireOwnerOrAdmin(UUID projectId, String actorSubject, boolean actorAdmin) {
        ProjectMeta project = requireProjectMeta(projectId);
        if (!actorAdmin && (actorSubject == null || !project.ownerSubject().equals(actorSubject.trim()))) {
            throw new ForbiddenException(ProjectMessageCode.PROJECT_FORBIDDEN);
        }
        return project;
    }

    private void requireViewer(UUID projectId, String actorSubject, boolean actorAdmin) {
        ProjectMeta project = requireProjectMeta(projectId);
        if (actorAdmin) {
            return;
        }
        if (actorSubject != null && project.ownerSubject().equals(actorSubject.trim())) {
            return;
        }
        if (hasAnyGrant(projectId, actorSubject)) {
            return;
        }
        throw new ForbiddenException(ProjectMessageCode.PROJECT_FORBIDDEN);
    }

    private static void requireActive(ProjectMeta project) {
        if ("ARCHIVED".equals(project.status())) {
            throw new ConflictException(ProjectMessageCode.PROJECT_ARCHIVED);
        }
    }

    private RepoMeta requireRepository(UUID projectId, String sourceKey) {
        List<RepoMeta> rows = db.query("""
                SELECT source_key, repository_url
                FROM project_repositories
                WHERE project_id = ? AND source_key = ?
                """, (rs, i) -> new RepoMeta(rs.getString(1), rs.getString(2)), projectId, sourceKey);
        if (rows.isEmpty()) {
            throw new ResourceNotFoundException(ProjectMessageCode.REPOSITORY_NOT_FOUND, sourceKey);
        }
        return rows.getFirst();
    }

    private static String validateKey(String key) {
        if (key == null || !key.matches("[a-z0-9]+([._-][a-z0-9]+)*") || key.length() > 64) {
            throw new IllegalArgumentException("Invalid sourceKey");
        }
        return key;
    }

    private static String validateUrl(String url) {
        if (url == null || url.isBlank() || url.length() > 512
                || (!url.trim().startsWith("https://github.com/") && !url.trim().startsWith("git@github.com:"))) {
            throw new IllegalArgumentException("Invalid repositoryUrl");
        }
        return url.trim();
    }

    private static String validateBranch(String branch) {
        String trimmed = branch.trim();
        if (trimmed.length() > 100 || trimmed.startsWith("-") || trimmed.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid defaultBranch");
        }
        return trimmed;
    }

    private static String validateEnvironment(String environment) {
        if (environment == null || !environment.matches("[A-Za-z0-9._-]{1,50}")) {
            throw new IllegalArgumentException("Invalid environment");
        }
        return environment;
    }

    private static String validatePrincipal(String principal) {
        if (principal == null || principal.isBlank() || principal.length() > 128) {
            throw new IllegalArgumentException("Invalid principal");
        }
        return principal.trim();
    }
}
