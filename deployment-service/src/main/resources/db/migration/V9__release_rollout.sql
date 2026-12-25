create table release_rollout (
    command_id uuid primary key references release_transitions(command_id),
    release_group_id uuid not null unique references release_groups(id),
    revision bigint not null,
    progress jsonb not null
);
