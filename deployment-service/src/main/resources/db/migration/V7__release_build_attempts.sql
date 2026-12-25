ALTER TABLE release_build_attempts
    ADD COLUMN manifest_version BIGINT,
    ADD COLUMN deadline_at TIMESTAMPTZ,
    ADD COLUMN image_repository VARCHAR(255),
    ADD COLUMN image_tag VARCHAR(100),
    ADD COLUMN image_digest VARCHAR(128);

UPDATE release_build_attempts a SET manifest_version=d.manifest_version,
    deadline_at=a.created_at + interval '15 minutes'
FROM deployments d WHERE d.id=a.deployment_id;

ALTER TABLE release_build_attempts ALTER COLUMN manifest_version SET NOT NULL,
    ALTER COLUMN deadline_at SET NOT NULL;

CREATE UNIQUE INDEX uq_active_release_build ON release_build_attempts(deployment_id)
    WHERE status IN ('DISPATCHED','BUILDING');
CREATE INDEX ix_release_build_expiry ON release_build_attempts(deadline_at)
    WHERE status IN ('DISPATCHED','BUILDING');
CREATE INDEX ix_pending_release_services ON deployments(release_group_id,service_key)
    WHERE service_key IS NOT NULL AND status='PENDING';
