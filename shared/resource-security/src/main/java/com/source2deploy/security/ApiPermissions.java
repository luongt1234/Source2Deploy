package com.source2deploy.security;

import java.util.List;

public final class ApiPermissions {
    private ApiPermissions() {}

    public record Rule(String method, String path, String permission) {}

    public static final List<Rule> RULES = List.of(
            new Rule("GET", "/api/v1/users/me", "identity:read"),
            new Rule("GET", "/api/v1/users/me/permissions", "identity:read"),
            new Rule("POST", "/api/v1/projects", "project:create"),
            new Rule("GET", "/api/v1/projects", "project:read"),
            new Rule("GET", "/api/v1/projects/*", "project:read"),
            new Rule("PATCH", "/api/v1/projects/*", "project:create"),
            new Rule("POST", "/api/v1/projects/*/archive", "project:create"),
            new Rule("POST", "/api/v1/projects/*/grants/resync", "project:create"),
            new Rule("POST", "/api/v1/projects/*/repositories", "project:create"),
            new Rule("GET", "/api/v1/projects/*/repositories", "project:read"),
            new Rule("DELETE", "/api/v1/projects/*/repositories/*", "project:create"),
            new Rule("POST", "/api/v1/projects/*/repositories/*/grants", "project:create"),
            new Rule("GET", "/api/v1/projects/*/repositories/*/grants", "project:read"),
            new Rule("DELETE", "/api/v1/projects/*/repositories/*/grants", "project:create"),
            new Rule("POST", "/api/v1/release-groups", "deployment:create"),
            new Rule("GET", "/api/v1/release-groups/*", "deployment:read"),
            new Rule("GET", "/api/v1/release-groups/*/runtime", "deployment:read"),
            new Rule("POST", "/api/v1/release-groups/*/approve", "deployment:create"),
            new Rule("POST", "/api/v1/release-groups/*/cancel", "deployment:cancel"),
            new Rule("POST", "/api/v1/release-groups/*/rollout/retry-rollback", "deployment:cancel"),
            new Rule("POST", "/api/v1/release-groups/*/services/*/retry", "deployment:create"),
            new Rule("POST", "/api/v1/deployments", "deployment:create"),
            new Rule("GET", "/api/v1/deployments/*", "deployment:read"),
            new Rule("GET", "/api/v1/deployments/*/stages", "deployment:read"),
            new Rule("POST", "/api/v1/deployments/*/cancel", "deployment:cancel"),
            new Rule("GET", "/api/v1/analyzer/jobs/*", "source:read"),
            new Rule("POST", "/api/v1/analyzer/jobs/trigger", "source:clone"),
            new Rule("POST", "/api/v1/sources/fetch", "source:clone"),
            new Rule("GET", "/api/v1/sources/*", "source:read"),
            new Rule("GET", "/api/v1/sources/project/*", "source:read"),
            new Rule("GET", "/api/v1/sources/repositories/project/*", "source:read"),
            new Rule("PUT", "/api/v1/sources/repositories/project/*", "source:clone"),
            new Rule("PATCH", "/api/v1/sources/repositories/project/*/sync", "source:clone"),
            new Rule("GET", "/api/v1/builds/*", "deployment:read"),
            new Rule("GET", "/api/v1/registry/images/*", "deployment:read"),
            new Rule("GET", "/api/v1/infra/deployments/*", "deployment:read"),
            new Rule("GET", "/api/v1/deploy/releases/*", "deployment:read"),
            new Rule("GET", "/api/v1/monitoring/logs/*", "deployment:read"),
            new Rule("GET", "/ws/builds/**", "deployment:read"),
            new Rule("GET", "/ws/monitoring/**", "deployment:read")
    );
}
