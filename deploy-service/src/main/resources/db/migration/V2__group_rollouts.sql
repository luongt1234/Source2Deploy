create table rollout_projects (
    project_id uuid not null, environment text not null, enabled boolean not null default false,
    primary key (project_id, environment)
);

-- The latest decision doubles as an outbox. Only its matching response advances the revision.
create table rollout_groups (
    command_id uuid primary key, release_group_id uuid not null unique,
    project_id uuid not null, environment text not null, plan jsonb not null,
    decision jsonb not null, phase text not null, published_at timestamptz, expires_at timestamptz,
    updated_at timestamptz not null default now()
);
create unique index rollout_first_release on rollout_groups(project_id, environment)
    where phase <> 'ROLLED_BACK';
create index rollout_pending on rollout_groups(updated_at) where published_at is null;
