ALTER TABLE analysis_jobs
    ALTER COLUMN deployment_id DROP NOT NULL;

ALTER TABLE analysis_jobs
    ADD COLUMN IF NOT EXISTS source_type VARCHAR(30) NOT NULL DEFAULT 'PIPELINE',
    ADD COLUMN IF NOT EXISTS stage_execution_id UUID,
    ADD COLUMN IF NOT EXISTS source_snapshot_id UUID,
    ADD COLUMN IF NOT EXISTS repository_url VARCHAR(512),
    ADD COLUMN IF NOT EXISTS branch VARCHAR(120),
    ADD COLUMN IF NOT EXISTS commit_hash VARCHAR(64),
    ADD COLUMN IF NOT EXISTS storage_path VARCHAR(512),
    ADD COLUMN IF NOT EXISTS requested_app_root VARCHAR(255),
    ADD COLUMN IF NOT EXISTS app_root VARCHAR(255),
    ADD COLUMN IF NOT EXISTS confidence_score INT,
    ADD COLUMN IF NOT EXISTS build_plan_json TEXT,
    ADD COLUMN IF NOT EXISTS signals_json TEXT,
    ADD COLUMN IF NOT EXISTS warnings_json TEXT,
    ADD COLUMN IF NOT EXISTS candidates_json TEXT,
    ADD COLUMN IF NOT EXISTS error_code VARCHAR(100),
    ADD COLUMN IF NOT EXISTS error_message TEXT,
    ADD COLUMN IF NOT EXISTS owner_id VARCHAR(128),
    ADD COLUMN IF NOT EXISTS lease_expires_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS claim_token UUID,
    ADD COLUMN IF NOT EXISTS terminal_event_id UUID,
    ADD COLUMN IF NOT EXISTS completed_at TIMESTAMP WITH TIME ZONE;

CREATE INDEX IF NOT EXISTS idx_analysis_jobs_project_id ON analysis_jobs(project_id);
CREATE INDEX IF NOT EXISTS idx_analysis_jobs_snapshot_id ON analysis_jobs(source_snapshot_id);
CREATE INDEX IF NOT EXISTS idx_analysis_jobs_status_lease ON analysis_jobs(status, lease_expires_at);
