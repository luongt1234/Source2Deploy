package com.source2deploy.projectservice.presentation.controller;

import com.source2deploy.common.web.response.ApiResponse;
import com.source2deploy.projectservice.application.service.ProjectRepositoryCatalog;
import com.source2deploy.projectservice.application.service.ProjectRepositoryCatalog.RepositoryGrant;
import com.source2deploy.projectservice.application.service.ProjectRepositoryCatalog.RepositorySource;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/projects/{projectId}/repositories")
@Tag(name = "Project Repositories", description = "Multi-repository sources and per-repository access grants")
public class ProjectRepositoryController {

    private final ProjectRepositoryCatalog catalog;

    public ProjectRepositoryController(ProjectRepositoryCatalog catalog) {
        this.catalog = catalog;
    }

    public record RegisterRepositoryRequest(
            String sourceKey,
            String repositoryUrl,
            String defaultBranch,
            UUID githubConnectionId
    ) {}

    public record GrantRequest(String environment, String principal) {}

    @PostMapping
    @Operation(summary = "Register a repository source for a polyrepo project")
    public ResponseEntity<ApiResponse<RepositorySource>> register(
            @PathVariable UUID projectId,
            @RequestBody RegisterRepositoryRequest request) {
        var created = catalog.register(projectId, request.sourceKey(), request.repositoryUrl(),
                request.defaultBranch(), request.githubConnectionId());
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(created));
    }

    @GetMapping
    @Operation(summary = "List registered repository sources for a project")
    public ResponseEntity<ApiResponse<List<RepositorySource>>> list(@PathVariable UUID projectId) {
        return ResponseEntity.ok(ApiResponse.ok(catalog.list(projectId)));
    }

    @PostMapping("/{sourceKey}/grants")
    @Operation(summary = "Grant a principal access to a repository source in an environment")
    public ResponseEntity<ApiResponse<RepositoryGrant>> grant(
            @PathVariable UUID projectId,
            @PathVariable String sourceKey,
            @RequestBody GrantRequest request) {
        var grant = catalog.grant(projectId, sourceKey, request.environment(), request.principal());
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.ok(grant));
    }

    @GetMapping("/{sourceKey}/grants")
    @Operation(summary = "List grants for a repository source")
    public ResponseEntity<ApiResponse<List<RepositoryGrant>>> listGrants(
            @PathVariable UUID projectId,
            @PathVariable String sourceKey) {
        return ResponseEntity.ok(ApiResponse.ok(catalog.listGrants(projectId, sourceKey)));
    }

    @DeleteMapping("/{sourceKey}/grants")
    @Operation(summary = "Revoke a principal's grant for a repository source in an environment")
    public ResponseEntity<Void> revokeGrant(
            @PathVariable UUID projectId,
            @PathVariable String sourceKey,
            @RequestParam String environment,
            @RequestParam String principal) {
        catalog.revokeGrant(projectId, sourceKey, environment, principal);
        return ResponseEntity.noContent().build();
    }
}
