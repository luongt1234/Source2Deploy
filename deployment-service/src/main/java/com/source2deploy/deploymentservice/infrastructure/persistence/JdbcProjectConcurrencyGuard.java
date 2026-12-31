package com.source2deploy.deploymentservice.infrastructure.persistence;

import com.source2deploy.deploymentservice.application.port.output.ProjectConcurrencyGuardPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * PostgreSQL-backed project concurrency guard using transaction-scoped advisory locks
 * to prevent concurrent spam across both single-app deployments and release groups.
 */
@Component
public class JdbcProjectConcurrencyGuard implements ProjectConcurrencyGuardPort {

    private final JdbcTemplate db;

    public JdbcProjectConcurrencyGuard(JdbcTemplate db) {
        this.db = db;
    }

    @Override
    public Optional<UUID> lockAndFindActiveRun(UUID projectId) {
        db.queryForObject("SELECT pg_advisory_xact_lock(hashtext(?))", Object.class, "s2d-project-run:" + projectId);

        List<UUID> activeGroups = db.queryForList("""
                SELECT g.id FROM release_groups g
                LEFT JOIN release_rollout r ON r.release_group_id = g.id
                WHERE g.project_id = ?
                  AND (
                      g.status IN (
                          'FETCHING_SOURCE', 'ANALYZING', 'AWAITING_APPROVAL',
                          'APPROVED', 'BUILDING', 'CANCEL_REQUESTED'
                      )
                      OR (r.progress ->> 'phase') IN ('PREPARING', 'ROLLING_OUT', 'ROLLING_BACK', 'CANCEL_REQUESTED')
                  )
                LIMIT 1
                """, UUID.class, projectId);
        if (!activeGroups.isEmpty()) {
            return Optional.of(activeGroups.getFirst());
        }

        List<UUID> activeDeployments = db.queryForList("""
                SELECT id FROM deployments
                WHERE project_id = ?
                  AND release_group_id IS NULL
                  AND workflow_version < 3
                  AND status NOT IN ('COMPLETED', 'FAILED', 'CANCELLED')
                LIMIT 1
                """, UUID.class, projectId);
        if (!activeDeployments.isEmpty()) {
            return Optional.of(activeDeployments.getFirst());
        }
        return Optional.empty();
    }
}
