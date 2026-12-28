package com.source2deploy.projectservice.application.service;

import com.source2deploy.common.exception.ConflictException;
import com.source2deploy.common.exception.ResourceNotFoundException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Manages multiple Git repository sources and independent per-repository environment grants per project.
 */
@Service
@Transactional
public class ProjectRepositoryCatalog {

    private final JdbcTemplate db;

    public ProjectRepositoryCatalog(JdbcTemplate db) {
        this.db = db;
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

    public RepositorySource register(UUID projectId, String sourceKey, String repositoryUrl,
                                     String defaultBranch, UUID githubConnectionId) {
        requireProject(projectId);
        String key = validateKey(sourceKey);
        String url = validateUrl(repositoryUrl);
        String branch = (defaultBranch == null || defaultBranch.isBlank()) ? "main" : validateBranch(defaultBranch);
        UUID id = UUID.randomUUID();
        try {
            db.update("""
                    insert into project_repositories(id, project_id, source_key, repository_url, default_branch, github_connection_id)
                    values (?, ?, ?, ?, ?, ?)
                    """, id, projectId, key, url, branch, githubConnectionId);
        } catch (DataIntegrityViolationException conflict) {
            throw new ConflictException("Repository sourceKey or URL already registered");
        }
        return db.queryForObject("""
                select id, project_id, source_key, repository_url, default_branch, github_connection_id, created_at
                from project_repositories where id = ?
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
    public List<RepositorySource> list(UUID projectId) {
        requireProject(projectId);
        return db.query("""
                select id, project_id, source_key, repository_url, default_branch, github_connection_id, created_at
                from project_repositories where project_id = ? order by source_key
                """, (rs, i) -> new RepositorySource(
                rs.getObject(1, UUID.class),
                rs.getObject(2, UUID.class),
                rs.getString(3),
                rs.getString(4),
                rs.getString(5),
                rs.getObject(6, UUID.class),
                rs.getTimestamp(7).toInstant()), projectId);
    }

    public RepositoryGrant grant(UUID projectId, String sourceKey, String environment, String principal) {
        String key = validateKey(sourceKey);
        requireRepository(projectId, key);
        String env = validateEnvironment(environment);
        String subject = validatePrincipal(principal);
        db.update("""
                insert into project_repository_grants(project_id, source_key, environment, principal)
                values (?, ?, ?, ?) on conflict do nothing
                """, projectId, key, env, subject);
        return db.queryForObject("""
                select project_id, source_key, environment, principal, granted_at
                from project_repository_grants
                where project_id = ? and source_key = ? and environment = ? and principal = ?
                """, (rs, i) -> new RepositoryGrant(
                rs.getObject(1, UUID.class),
                rs.getString(2),
                rs.getString(3),
                rs.getString(4),
                rs.getTimestamp(5).toInstant()), projectId, key, env, subject);
    }

    @Transactional(readOnly = true)
    public List<RepositoryGrant> listGrants(UUID projectId, String sourceKey) {
        String key = validateKey(sourceKey);
        requireRepository(projectId, key);
        return db.query("""
                select project_id, source_key, environment, principal, granted_at
                from project_repository_grants where project_id = ? and source_key = ?
                order by environment, principal
                """, (rs, i) -> new RepositoryGrant(
                rs.getObject(1, UUID.class),
                rs.getString(2),
                rs.getString(3),
                rs.getString(4),
                rs.getTimestamp(5).toInstant()), projectId, key);
    }

    public void revokeGrant(UUID projectId, String sourceKey, String environment, String principal) {
        String key = validateKey(sourceKey);
        requireRepository(projectId, key);
        db.update("""
                delete from project_repository_grants
                where project_id = ? and source_key = ? and environment = ? and principal = ?
                """, projectId, key, validateEnvironment(environment), validatePrincipal(principal));
    }

    @Transactional(readOnly = true)
    public boolean hasAccessToAll(UUID projectId, String environment, String principal, List<String> sourceKeys) {
        if (sourceKeys == null || sourceKeys.isEmpty()) return false;
        var distinct = sourceKeys.stream().distinct().toList();
        for (String key : distinct) {
            Integer count = db.queryForObject("""
                    select count(*) from project_repository_grants
                    where project_id = ? and source_key = ? and environment = ? and principal = ?
                    """, Integer.class, projectId, key, environment, principal);
            if (count == null || count == 0) return false;
        }
        return true;
    }

    private void requireProject(UUID projectId) {
        Integer count = db.queryForObject("select count(*) from projects where id = ?", Integer.class, projectId);
        if (count == null || count == 0) {
            throw new ResourceNotFoundException("Project", projectId.toString());
        }
    }

    private void requireRepository(UUID projectId, String sourceKey) {
        Integer count = db.queryForObject(
                "select count(*) from project_repositories where project_id = ? and source_key = ?",
                Integer.class, projectId, sourceKey);
        if (count == null || count == 0) {
            throw new ResourceNotFoundException("Repository", sourceKey);
        }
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
