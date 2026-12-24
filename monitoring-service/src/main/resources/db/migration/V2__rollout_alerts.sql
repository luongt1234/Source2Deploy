create table rollout_alerts (
    command_id uuid not null, reason text not null,
    event_id uuid not null unique, envelope jsonb not null,
    created_at timestamptz not null default now(), published_at timestamptz,
    primary key (command_id,reason)
);
create index rollout_alerts_outbox on rollout_alerts(created_at) where published_at is null;
