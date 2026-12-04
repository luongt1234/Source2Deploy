-- ============================================================================
-- V2: Deployment Workflow State Machine, Stage Execution Metadata & Timeline
-- Preserves readability of legacy V1 rows (workflow_version = 1).
-- ============================================================================

ALTER TABLE deployments
    ADD COLUMN IF NOT EXISTS environment VARCHAR(50) NOT NULL DEFAULT 'production',
    ADD COLUMN IF NOT EXISTS workflow_version INT NOT NULL DEFAULT 1,
    ADD COLUMN IF NOT EXISTS source_snapshot_id UUID,
    ADD COLUMN IF NOT EXISTS source_storage_path VARCHAR(512),
    ADD COLUMN IF NOT EXISTS analysis_job_id UUID,
    ADD COLUMN IF NOT EXISTS build_tool VARCHAR(50),
    ADD COLUMN IF NOT EXISTS dockerfile_path VARCHAR(255),
    ADD COLUMN IF NOT EXISTS container_port INT,
    ADD COLUMN IF NOT EXISTS build_job_id UUID,
    ADD COLUMN IF NOT EXISTS image_repository VARCHAR(255),
    ADD COLUMN IF NOT EXISTS image_tag VARCHAR(100),
    ADD COLUMN IF NOT EXISTS image_digest VARCHAR(128),
    ADD COLUMN IF NOT EXISTS ecs_cluster_arn VARCHAR(512),
    ADD COLUMN IF NOT EXISTS target_group_arn VARCHAR(512),
    ADD COLUMN IF NOT EXISTS alb_dns_name VARCHAR(512),
    ADD COLUMN IF NOT EXISTS release_id UUID,
    ADD COLUMN IF NOT EXISTS error_code VARCHAR(100),
    ADD COLUMN IF NOT EXISTS error_message TEXT,
    ADD COLUMN IF NOT EXISTS completed_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS created_by VARCHAR(128);

ALTER TABLE deployment_stages
    ADD COLUMN IF NOT EXISTS stage_execution_id UUID,
    ADD COLUMN IF NOT EXISTS sequence_order INT NOT NULL DEFAULT 1,
    ADD COLUMN IF NOT EXISTS attempt INT NOT NULL DEFAULT 1,
    ADD COLUMN IF NOT EXISTS deadline_at TIMESTAMP WITH TIME ZONE,
    ADD COLUMN IF NOT EXISTS error_code VARCHAR(100);

UPDATE deployment_stages
SET stage_execution_id = id
WHERE stage_execution_id IS NULL;

ALTER TABLE deployment_stages
    ALTER COLUMN stage_execution_id SET NOT NULL;

CREATE INDEX IF NOT EXISTS idx_deployments_project_env ON deployments(project_id, environment);
CREATE INDEX IF NOT EXISTS idx_deployment_stages_execution_id ON deployment_stages(stage_execution_id);
CREATE INDEX IF NOT EXISTS idx_deployment_stages_deadline ON deployment_stages(status, deadline_at)
    WHERE deadline_at IS NOT NULL;
