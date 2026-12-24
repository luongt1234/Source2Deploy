create table release_rollout_controls (
    request_id uuid primary key,
    release_group_id uuid not null references release_groups(id),
    command_id uuid not null references release_transitions(command_id),
    operation text not null,
    expected_revision bigint not null,
    requested_by text not null,
    requested_at timestamptz not null default now(),
    request jsonb not null,
    outcome text,
    decision_revision bigint,
    unique(command_id,operation,expected_revision)
);
create index release_control_history on release_rollout_controls(release_group_id,requested_at desc);
