-- A node is enrolled by its actual Docker Engine ID. A cluster is the set of
-- nodes allowed to host a given (project, environment).
create table sandbox_nodes (
    engine_id text primary key,
    accepting boolean not null default false,
    memory_mb integer not null check (memory_mb > 0),
    cpu_millis integer not null check (cpu_millis > 0)
);

create table sandbox_cluster_members (
    project_id uuid not null, environment text not null,
    engine_id text not null references sandbox_nodes,
    primary key(project_id,environment,engine_id)
);

alter table sandbox_commands
    add column engine_id text references sandbox_nodes,
    add column reserved_memory_mb integer not null default 0,
    add column reserved_cpu_millis integer not null default 0;
create index sandbox_node_reservations on sandbox_commands(engine_id)
    where status in ('PENDING','STAGING','PREPARED','RETIRING');
