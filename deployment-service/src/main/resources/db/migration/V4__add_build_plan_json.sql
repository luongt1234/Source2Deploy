ALTER TABLE deployments
    ADD COLUMN IF NOT EXISTS build_plan_json TEXT;
