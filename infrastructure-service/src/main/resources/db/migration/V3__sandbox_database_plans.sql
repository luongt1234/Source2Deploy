-- Existing attestations have no approved plan. They cannot provision a target by themselves.
alter table sandbox_migrations
    add column plan jsonb,
    add column runtime_role text,
    add column access_mode text check (access_mode in ('READ_ONLY','READ_WRITE')),
    add column approved_digest text,
    add column applied_at timestamptz,
    add column failed_at timestamptz;

-- A change to the intended scope, permissions or ordered operations requires fresh approval.
create function sandbox_migration_digest(m sandbox_migrations) returns text
language sql stable as $$
    select encode(sha256(convert_to(jsonb_build_array(
        m.project_id, m.environment, m.service_key, m.database_name, m.schema_version,
        m.runtime_role, m.access_mode, m.backwards_compatible, m.plan
    )::text, 'UTF8')), 'hex')
$$;

alter table sandbox_commands add column database_plans jsonb;
