-- Operator-managed permissions. Empty tables deny provisioning.
create table sandbox_services (
    project_id uuid not null,
    environment text not null,
    service_key text not null,
    port integer not null check (port between 1 and 65535),
    allow_public boolean not null default false,
    uid integer not null check (uid between 10000 and 60000),
    memory_mb integer not null check (memory_mb between 64 and 2048),
    cpu_millis integer not null check (cpu_millis between 100 and 2000),
    registry_read boolean not null default false,
    database_name text,
    schema_version bigint check (schema_version > 0),
    check ((database_name is null) = (schema_version is null)),
    primary key (project_id, environment, service_key),
    unique (project_id, environment, uid),
    unique (project_id, environment, database_name)
);

create table sandbox_image_reviews (
    project_id uuid not null, environment text not null, service_key text not null,
    image_ref text not null,
    scan_passed boolean not null default false,
    sbom_verified boolean not null default false,
    provenance_verified boolean not null default false,
    signature_verified boolean not null default false,
    retain_until timestamptz not null,
    primary key (project_id, environment, service_key, image_ref),
    foreign key (project_id, environment, service_key) references sandbox_services
);

create table sandbox_secret_versions (
    version_id uuid primary key,
    project_id uuid not null, environment text not null, service_key text not null,
    var_key text not null, enabled boolean not null default false,
    foreign key (project_id, environment, service_key) references sandbox_services
);

create table sandbox_migrations (
    project_id uuid not null, environment text not null, service_key text not null,
    database_name text not null, schema_version bigint not null check (schema_version > 0),
    approved_by text check (length(trim(approved_by)) > 0),
    backwards_compatible boolean not null default false,
    status text not null check (status in ('PENDING','APPLIED','FAILED')),
    primary key (project_id, environment, database_name, schema_version),
    foreign key (project_id, environment, service_key) references sandbox_services
);

create table sandbox_commands (
    command_id uuid primary key,
    release_group_id uuid not null unique,
    project_id uuid not null, environment text not null,
    payload jsonb not null,
    status text not null check (status in ('PENDING','STAGING','PREPARED','REJECTED','RETIRING','RETIRED')),
    next_attempt timestamptz default now(),
    created_at timestamptz not null default now(),
    result jsonb,
    published_at timestamptz
);
create index sandbox_pending on sandbox_commands(next_attempt) where next_attempt is not null;
create unique index sandbox_active on sandbox_commands(project_id, environment)
    where status in ('PENDING','STAGING','PREPARED','RETIRING');
