-- No GC task may collect a digest while any active command or rollback window references it.
create table sandbox_image_holds (
    command_id uuid not null references sandbox_commands,
    service_key text not null,
    image_ref text not null,
    build_job_id uuid not null,
    registry_tag text not null,
    statement_sha256 text not null,
    sbom_sha256 text not null,
    verified_at timestamptz not null default now(),
    protected_until timestamptz not null default 'infinity',
    primary key (command_id, service_key)
);
create index sandbox_digest_protection on sandbox_image_holds(image_ref, protected_until);
