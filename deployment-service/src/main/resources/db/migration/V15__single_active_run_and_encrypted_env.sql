-- ============================================================================
-- V15: Single active deployment/release-group per project (#34)
--      & eliminate plaintext secret storage in deployment_env_vars (#17)
-- ============================================================================

-- 1. Track project_id directly on release_groups so DB enforces single active group per project
ALTER TABLE release_groups
    ADD COLUMN IF NOT EXISTS project_id UUID;

UPDATE release_groups g
SET project_id = d.project_id
FROM deployments d
WHERE d.id = g.coordinator_id
  AND g.project_id IS NULL;

ALTER TABLE release_groups
    ALTER COLUMN project_id SET NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS uq_active_release_group_per_project
    ON release_groups (project_id)
    WHERE status IN (
        'FETCHING_SOURCE',
        'ANALYZING',
        'AWAITING_APPROVAL',
        'APPROVED',
        'BUILDING',
        'CANCEL_REQUESTED'
    );

-- Enforce single active single-app deployment per project (excludes release-group rows where workflow_version = 3)
CREATE UNIQUE INDEX IF NOT EXISTS uq_active_single_deployment_per_project
    ON deployments (project_id)
    WHERE release_group_id IS NULL
      AND workflow_version < 3
      AND status IN (
          'PENDING',
          'FETCHING_SOURCE',
          'ANALYZING',
          'BUILDING',
          'PUSHING_IMAGE',
          'PROVISIONING_INFRA',
          'DEPLOYING',
          'CANCEL_REQUESTED'
      );

-- 2. Eliminate plaintext var_value column from deployment_env_vars (#17)
ALTER TABLE deployment_env_vars
    ADD COLUMN IF NOT EXISTS encrypted_value TEXT,
    ADD COLUMN IF NOT EXISTS encryption_alg VARCHAR(32) NOT NULL DEFAULT 'AES-256-GCM';

ALTER TABLE deployment_env_vars
    DROP COLUMN IF EXISTS var_value;
