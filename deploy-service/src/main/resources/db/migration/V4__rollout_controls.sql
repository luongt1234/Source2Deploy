create table rollout_controls (
    request_id uuid primary key,
    command_id uuid not null references rollout_groups(command_id),
    response jsonb not null,
    created_at timestamptz not null default now(),
    published_at timestamptz
);
create index rollout_control_pending on rollout_controls(created_at) where published_at is null;
