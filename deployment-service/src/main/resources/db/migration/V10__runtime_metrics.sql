alter table release_rollout add column occurred_at timestamptz;

create table release_runtime_samples (
    event_id uuid primary key,
    release_group_id uuid not null references release_groups(id),
    sampled_until timestamptz not null,
    sample jsonb not null,
    unique (release_group_id,sampled_until)
);

create table release_runtime_alerts (
    release_group_id uuid not null references release_groups(id),
    reason text not null,
    alert jsonb not null,
    primary key (release_group_id,reason)
);
