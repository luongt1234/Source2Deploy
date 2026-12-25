drop index sandbox_active;
alter table sandbox_commands add column stable boolean not null default false,
    add column switch_deadline timestamptz,
    add column alternate boolean not null default false,
    add column previous_command_id uuid references sandbox_commands(command_id);
create unique index sandbox_active on sandbox_commands(project_id,environment)
    where not stable and status in ('PENDING','STAGING','PREPARED','RETIRING');
create unique index sandbox_live on sandbox_commands(project_id,environment)
    where stable and status='PREPARED';
create unique index sandbox_slot on sandbox_commands(project_id,environment,alternate)
    where status in ('PENDING','STAGING','PREPARED','RETIRING');
