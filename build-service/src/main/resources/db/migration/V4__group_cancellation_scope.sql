ALTER TABLE build_cancellations
    ADD COLUMN group_ref JSONB NOT NULL DEFAULT 'null'::jsonb,
    DROP CONSTRAINT build_cancellations_pkey,
    ADD PRIMARY KEY (job_id, deployment_id, stage_id, group_ref);
