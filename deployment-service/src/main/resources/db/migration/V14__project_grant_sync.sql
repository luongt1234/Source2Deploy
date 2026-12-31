CREATE TABLE IF NOT EXISTS release_project_grant_sync (
    project_id UUID NOT NULL,
    environment VARCHAR(50) NOT NULL,
    principal VARCHAR(128) NOT NULL,
    repository_url VARCHAR(512) NOT NULL,
    last_revision BIGINT NOT NULL,
    active BOOLEAN NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (project_id, environment, principal, repository_url)
);
