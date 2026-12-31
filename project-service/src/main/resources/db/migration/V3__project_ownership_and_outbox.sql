ALTER TABLE projects
    ADD COLUMN IF NOT EXISTS owner_subject VARCHAR(128),
    ADD COLUMN IF NOT EXISTS description VARCHAR(1000);

UPDATE projects
SET owner_subject = 'legacy-system'
WHERE owner_subject IS NULL;

ALTER TABLE projects
    ALTER COLUMN owner_subject SET NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_projects_owner_lower_name
    ON projects (owner_subject, lower(name));

CREATE INDEX IF NOT EXISTS idx_projects_owner_status
    ON projects (owner_subject, status, created_at DESC);

-- Backfill a primary repository record for legacy V1 projects that do not have one yet.
INSERT INTO project_repositories (id, project_id, source_key, repository_url, default_branch, github_connection_id, created_at)
SELECT p.id, p.id, 'primary', p.repository_url, p.default_branch, p.github_connection_id, p.created_at
FROM projects p
WHERE NOT EXISTS (
    SELECT 1 FROM project_repositories r WHERE r.project_id = p.id
);

-- Monotonic per-tuple revision ledger preventing out-of-order grant/revoke replays downstream.
CREATE TABLE IF NOT EXISTS project_grant_ledger (
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    repository_url VARCHAR(512) NOT NULL,
    environment VARCHAR(50) NOT NULL,
    principal VARCHAR(128) NOT NULL,
    revision BIGINT NOT NULL,
    active BOOLEAN NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (project_id, repository_url, environment, principal)
);

-- Backfill ledger entries for any V2 grants that existed prior to V3.
INSERT INTO project_grant_ledger (project_id, repository_url, environment, principal, revision, active, updated_at)
SELECT g.project_id, r.repository_url, g.environment, g.principal, 1, TRUE, g.granted_at
FROM project_repository_grants g
JOIN project_repositories r
  ON r.project_id = g.project_id AND r.source_key = g.source_key
ON CONFLICT (project_id, repository_url, environment, principal) DO NOTHING;

CREATE TABLE IF NOT EXISTS project_outbox_events (
    id UUID PRIMARY KEY,
    aggregate_id UUID NOT NULL,
    topic VARCHAR(128) NOT NULL,
    partition_key VARCHAR(128) NOT NULL,
    event_type VARCHAR(128) NOT NULL,
    payload TEXT NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    attempts INT NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    last_error VARCHAR(500),
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMP WITH TIME ZONE
);

CREATE INDEX IF NOT EXISTS idx_project_outbox_pending
    ON project_outbox_events (status, next_attempt_at, created_at)
    WHERE status = 'PENDING';
