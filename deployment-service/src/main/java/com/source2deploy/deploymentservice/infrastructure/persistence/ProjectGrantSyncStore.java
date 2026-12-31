package com.source2deploy.deploymentservice.infrastructure.persistence;

import com.source2deploy.event.project.ProjectGrantChangedEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * Applies ProjectGrantChangedEvent to release_project_grants with idempotent inbox deduplication
 * and monotonic per-tuple revision fencing so stale GRANTED retries can never resurrect a REVOKED grant.
 */
@Repository
public class ProjectGrantSyncStore {

    public static final String CONSUMER_NAME = "project-grant-sync";

    public enum Outcome {
        APPLIED,
        IGNORED_DUPLICATE,
        IGNORED_STALE
    }

    private final JdbcTemplate db;

    public ProjectGrantSyncStore(JdbcTemplate db) {
        this.db = db;
    }

    @Transactional
    public Outcome apply(UUID eventId, ProjectGrantChangedEvent event) {
        int inboxInserted = db.update("""
                INSERT INTO deployment_inbox_events (id, consumer_name, event_id, deployment_id, event_type, outcome)
                VALUES (?, ?, ?, NULL, 'ProjectGrantChangedEvent', 'APPLIED')
                ON CONFLICT (consumer_name, event_id) DO NOTHING
                """, UUID.randomUUID(), CONSUMER_NAME, eventId);
        if (inboxInserted == 0) {
            return Outcome.IGNORED_DUPLICATE;
        }

        boolean active = event.action() == ProjectGrantChangedEvent.Action.GRANTED;
        int syncUpdated = db.update("""
                INSERT INTO release_project_grant_sync
                    (project_id, environment, principal, repository_url, last_revision, active, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, now())
                ON CONFLICT (project_id, environment, principal, repository_url)
                DO UPDATE SET last_revision = EXCLUDED.last_revision,
                              active = EXCLUDED.active,
                              updated_at = now()
                WHERE release_project_grant_sync.last_revision < EXCLUDED.last_revision
                """,
                event.projectId(), event.environment(), event.principal(), event.repositoryUrl(),
                event.revision(), active);

        if (syncUpdated == 0) {
            db.update("""
                    UPDATE deployment_inbox_events
                    SET outcome = 'IGNORED_STALE'
                    WHERE consumer_name = ? AND event_id = ?
                    """, CONSUMER_NAME, eventId);
            return Outcome.IGNORED_STALE;
        }

        if (active) {
            db.update("""
                    INSERT INTO release_project_grants (project_id, environment, principal, repository_url)
                    VALUES (?, ?, ?, ?)
                    ON CONFLICT DO NOTHING
                    """, event.projectId(), event.environment(), event.principal(), event.repositoryUrl());
        } else {
            db.update("""
                    DELETE FROM release_project_grants
                    WHERE project_id = ? AND environment = ? AND principal = ? AND repository_url = ?
                    """, event.projectId(), event.environment(), event.principal(), event.repositoryUrl());
        }
        return Outcome.APPLIED;
    }
}
