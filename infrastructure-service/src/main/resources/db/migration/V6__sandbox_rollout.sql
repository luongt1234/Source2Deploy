alter table sandbox_commands
    add column rollout_revision bigint not null default 0,
    add column rollout_action jsonb,
    add column rollout_due timestamptz,
    add column runtime_result jsonb,
    add column runtime_published_at timestamptz;

create index sandbox_rollout_pending on sandbox_commands(rollout_due) where rollout_due is not null;
