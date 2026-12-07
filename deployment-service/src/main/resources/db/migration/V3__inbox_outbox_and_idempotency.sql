-- ============================================================================
-- V3: Transactional Inbox, Claim/Lease Outbox, Idempotency Keys & Secret Refs
-- ============================================================================

CREATE TABLE IF NOT EXISTS deployment_inbox_events (
    id UUID PRIMARY KEY,
    consumer_name VARCHAR(100) NOT NULL,
    event_id UUID NOT NULL,
    deployment_id UUID,
    event_type VARCHAR(100) NOT NULL,
    outcome VARCHAR(50) NOT NULL,
    processed_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_deployment_inbox_consumer_event UNIQUE (consumer_name, event_id)
);

CREATE INDEX IF NOT EXISTS idx_deployment_inbox_deployment_id ON deployment_inbox_events(deployment_id);

CREATE TABLE IF NOT EXISTS deployment_outbox_events (
    id UUID PRIMARY KEY,
    deployment_id UUID NOT NULL,
    stage_execution_id UUID,
    topic VARCHAR(100) NOT NULL,
    partition_key VARCHAR(128) NOT NULL,
    event_type VARCHAR(100) NOT NULL,
    payload TEXT NOT NULL,
    status VARCHAR(30) NOT NULL DEFAULT 'PENDING',
    retry_count INT NOT NULL DEFAULT 0,
    next_retry_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    claimed_by VARCHAR(128),
    claim_expires_at TIMESTAMP WITH TIME ZONE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at TIMESTAMP WITH TIME ZONE,
    last_error TEXT,
    CONSTRAINT chk_deploy_outbox_status
        CHECK (status IN ('PENDING', 'CLAIMED', 'PUBLISHED', 'CANCELLED', 'DEAD_LETTER'))
);

CREATE INDEX IF NOT EXISTS idx_deploy_outbox_pending
    ON deployment_outbox_events(status, next_retry_at, created_at);
CREATE INDEX IF NOT EXISTS idx_deploy_outbox_deployment_id
    ON deployment_outbox_events(deployment_id);

CREATE TABLE IF NOT EXISTS deployment_idempotency_keys (
    id UUID PRIMARY KEY,
    principal_id VARCHAR(128) NOT NULL,
    project_id UUID NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_fingerprint VARCHAR(64) NOT NULL,
    deployment_id UUID NOT NULL REFERENCES deployments(id) ON DELETE CASCADE,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_deploy_idempotency_principal_project_key
        UNIQUE (principal_id, project_id, idempotency_key)
);

CREATE TABLE IF NOT EXISTS deployment_env_vars (
    id UUID PRIMARY KEY,
    deployment_id UUID NOT NULL REFERENCES deployments(id) ON DELETE CASCADE,
    var_key VARCHAR(255) NOT NULL,
    secret_ref VARCHAR(255) NOT NULL,
    var_value TEXT NOT NULL,
    is_sensitive BOOLEAN NOT NULL DEFAULT TRUE,
    CONSTRAINT uq_deploy_env_vars_dep_key UNIQUE (deployment_id, var_key)
);
