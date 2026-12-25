drop index rollout_first_release;
alter table rollout_groups add column stable boolean not null default false,
    add column previous_command_id uuid references rollout_groups(command_id);
update rollout_groups set stable=true where phase='HEALTHY';
create unique index rollout_stable on rollout_groups(project_id, environment) where stable;
create unique index rollout_in_progress on rollout_groups(project_id, environment)
    where phase not in ('HEALTHY','ROLLED_BACK');
