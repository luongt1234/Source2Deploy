ALTER TABLE release_project_grants DROP CONSTRAINT release_project_grants_pkey;
ALTER TABLE release_project_grants ADD PRIMARY KEY (project_id, environment, principal, repository_url);

CREATE TABLE release_group_sources (
    id UUID PRIMARY KEY,
    release_group_id UUID NOT NULL REFERENCES release_groups(id) ON DELETE CASCADE,
    source_key VARCHAR(64) NOT NULL,
    repository_url VARCHAR(512) NOT NULL,
    branch VARCHAR(100) NOT NULL,
    requested_commit_hash VARCHAR(64),
    fetch_deployment_id UUID UNIQUE NOT NULL REFERENCES deployments(id),
    stage_id UUID NOT NULL,
    fetch_command_id UUID UNIQUE NOT NULL,
    analysis_command_id UUID UNIQUE,
    status VARCHAR(40) NOT NULL,
    commit_hash VARCHAR(64),
    storage_path VARCHAR(512),
    archive_checksum VARCHAR(64),
    archive_size BIGINT,
    snapshot_expires_at TIMESTAMPTZ,
    proposal_json TEXT,
    error_code VARCHAR(100),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (release_group_id, source_key),
    UNIQUE (release_group_id, repository_url)
);

CREATE INDEX ix_release_group_sources_group ON release_group_sources(release_group_id);
