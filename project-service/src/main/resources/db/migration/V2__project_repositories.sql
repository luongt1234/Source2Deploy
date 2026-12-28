CREATE TABLE project_repositories (
    id UUID PRIMARY KEY,
    project_id UUID NOT NULL REFERENCES projects(id) ON DELETE CASCADE,
    source_key VARCHAR(64) NOT NULL,
    repository_url VARCHAR(512) NOT NULL,
    default_branch VARCHAR(100) NOT NULL DEFAULT 'main',
    github_connection_id UUID,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE (project_id, source_key),
    UNIQUE (project_id, repository_url)
);

CREATE INDEX idx_project_repositories_project ON project_repositories(project_id);

CREATE TABLE project_repository_grants (
    project_id UUID NOT NULL,
    source_key VARCHAR(64) NOT NULL,
    environment VARCHAR(50) NOT NULL,
    principal VARCHAR(128) NOT NULL,
    granted_at TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (project_id, source_key, environment, principal),
    FOREIGN KEY (project_id, source_key)
        REFERENCES project_repositories(project_id, source_key) ON DELETE CASCADE
);
