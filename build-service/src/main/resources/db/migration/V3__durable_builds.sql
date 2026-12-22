ALTER TABLE build_jobs
    ADD COLUMN stage_execution_id UUID,
    ADD COLUMN command JSONB,
    ADD COLUMN runner_mode VARCHAR(24),
    ADD COLUMN deadline_at TIMESTAMPTZ,
    ADD COLUMN started_at TIMESTAMPTZ,
    ADD COLUMN finished_at TIMESTAMPTZ,
    ADD COLUMN attempt INTEGER NOT NULL DEFAULT 0,
    ADD COLUMN available_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    ADD COLUMN claim_token UUID,
    ADD COLUMN lease_until TIMESTAMPTZ,
    ADD COLUMN error_code VARCHAR(80),
    ADD COLUMN push_manifest BYTEA,
    ADD COLUMN push_size BIGINT,
    ADD COLUMN push_digest VARCHAR(128),
    ADD COLUMN push_repository VARCHAR(255);

CREATE INDEX build_queue ON build_jobs(status, available_at, lease_until)
    WHERE status IN ('QUEUED','BUILDING');
ALTER TABLE container_images ADD COLUMN build_job_id UUID UNIQUE REFERENCES build_jobs(id);
CREATE TABLE build_cancellations (
    job_id UUID NOT NULL, deployment_id UUID NOT NULL, stage_id UUID NOT NULL,
    PRIMARY KEY(job_id, deployment_id, stage_id)
);
CREATE TABLE build_rejections (
    event_id UUID PRIMARY KEY, job_id UUID, reason VARCHAR(80) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE build_outbox (
    event_id UUID PRIMARY KEY,
    job_id UUID NOT NULL REFERENCES build_jobs(id),
    topic VARCHAR(64) NOT NULL,
    envelope TEXT NOT NULL,
    available_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    attempts INTEGER NOT NULL DEFAULT 0,
    published_at TIMESTAMPTZ,
    UNIQUE (job_id, topic)
);
CREATE INDEX build_pending ON build_outbox(available_at) WHERE published_at IS NULL;
