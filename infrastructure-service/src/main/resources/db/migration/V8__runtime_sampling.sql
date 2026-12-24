-- Keep slow Docker reads and broker acknowledgements off the rollout lock.
create table sandbox_sampling (
    command_id uuid primary key references sandbox_commands(command_id),
    sampled_until timestamptz not null,
    due_at timestamptz not null default now(),
    pending jsonb
);
create index sandbox_sampling_due on sandbox_sampling(due_at);
create index sandbox_sampling_pending on sandbox_sampling(sampled_until) where pending is not null;
