CREATE TABLE release_transitions (
    release_group_id UUID NOT NULL,
    manifest_version BIGINT NOT NULL,
    transition VARCHAR(64) NOT NULL,
    command_id UUID NOT NULL UNIQUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (release_group_id, manifest_version, transition),
    FOREIGN KEY (release_group_id, manifest_version)
        REFERENCES release_approvals(release_group_id, manifest_version)
);
