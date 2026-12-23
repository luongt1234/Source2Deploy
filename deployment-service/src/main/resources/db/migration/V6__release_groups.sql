-- Grants are provisioned independently of caller-supplied release requests.
CREATE TABLE release_project_grants (
    project_id UUID NOT NULL,
    environment VARCHAR(50) NOT NULL,
    principal VARCHAR(128) NOT NULL,
    repository_url VARCHAR(512) NOT NULL,
    PRIMARY KEY (project_id, environment, principal)
);

CREATE TABLE release_groups (
    id UUID PRIMARY KEY,
    coordinator_id UUID UNIQUE NOT NULL REFERENCES deployments(id) DEFERRABLE INITIALLY DEFERRED,
    status VARCHAR(40) NOT NULL,
    stage_id UUID NOT NULL,
    fetch_command_id UUID UNIQUE NOT NULL,
    analysis_command_id UUID UNIQUE,
    manifest_version BIGINT,
    snapshot_expires_at TIMESTAMPTZ,
    deadline_at TIMESTAMPTZ,
    error_code VARCHAR(100),
    version BIGINT NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_release_deadline ON release_groups(deadline_at) WHERE deadline_at IS NOT NULL;

CREATE TABLE release_manifests (
    release_group_id UUID NOT NULL REFERENCES release_groups(id),
    manifest_version BIGINT NOT NULL CHECK (manifest_version > 0),
    proposal_json TEXT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (release_group_id, manifest_version)
);

CREATE TABLE release_approvals (
    release_group_id UUID PRIMARY KEY,
    manifest_version BIGINT NOT NULL,
    approved_json TEXT NOT NULL,
    approved_by VARCHAR(128) NOT NULL,
    approved_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (release_group_id, manifest_version),
    FOREIGN KEY (release_group_id, manifest_version)
        REFERENCES release_manifests(release_group_id, manifest_version)
);

ALTER TABLE deployments
    ADD COLUMN release_group_id UUID REFERENCES release_groups(id),
    ADD COLUMN service_key VARCHAR(128),
    ADD COLUMN manifest_version BIGINT,
    ADD CONSTRAINT uq_release_service UNIQUE (release_group_id, service_key),
    ADD CONSTRAINT ck_release_link CHECK (
        (service_key IS NULL AND manifest_version IS NULL)
        OR (release_group_id IS NOT NULL AND service_key IS NOT NULL AND manifest_version IS NOT NULL)
    ),
    ADD CONSTRAINT fk_deployment_approval FOREIGN KEY (release_group_id, manifest_version)
        REFERENCES release_approvals(release_group_id, manifest_version);
CREATE UNIQUE INDEX uq_release_coordinator ON deployments(release_group_id) WHERE service_key IS NULL;

CREATE TABLE release_build_attempts (
    job_id UUID PRIMARY KEY,
    deployment_id UUID NOT NULL REFERENCES deployments(id),
    stage_execution_id UUID NOT NULL UNIQUE,
    attempt INT NOT NULL CHECK (attempt > 0),
    status VARCHAR(40) NOT NULL,
    error_code VARCHAR(100),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    completed_at TIMESTAMPTZ,
    UNIQUE (deployment_id, attempt)
);

CREATE TABLE release_commands (
    principal VARCHAR(128) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_json JSONB NOT NULL,
    result_json TEXT,
    PRIMARY KEY (principal, idempotency_key)
);
