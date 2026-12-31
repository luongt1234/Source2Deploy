package com.source2deploy.projectservice.presentation.controller;

import com.source2deploy.common.security.CurrentUser;
import com.source2deploy.common.security.UserPrincipal;
import com.source2deploy.common.web.response.ApiResponse;
import com.source2deploy.projectservice.application.service.ProjectRepositoryCatalog;
import com.source2deploy.projectservice.application.service.ProjectRepositoryCatalog.RepositoryGrant;
import com.source2deploy.projectservice.application.service.ProjectRepositoryCatalog.RepositorySource;
import com.source2deploy.projectservice.domain.exception.ProjectMessageCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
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
            @NotBlank String sourceKey,
            @NotBlank String repositoryUrl,
            String defaultBranch,
            UUID githubConnectionId
    ) {}

    public record GrantRequest(
            @NotBlank String environment,
            @NotBlank String principal
    ) {}

    @PostMapping
    @Operation(summary = "Register a repository source for a polyrepo project (owner or admin only)")
    public ResponseEntity<ApiResponse<RepositorySource>> register(
            @CurrentUser(required = true) UserPrincipal principal,
            @PathVariable UUID projectId,
            @Valid @RequestBody RegisterRepositoryRequest request) {
        var created = catalog.register(projectId, request.sourceKey(), request.repositoryUrl(),
                request.defaultBranch(), request.githubConnectionId(),
                principal.subject(), principal.isAdmin());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(created, ProjectMessageCode.REPOSITORY_REGISTERED));
    }

    @GetMapping
    @Operation(summary = "List registered repository sources for a project")
    public ResponseEntity<ApiResponse<List<RepositorySource>>> list(
            @CurrentUser(required = true) UserPrincipal principal,
            @PathVariable UUID projectId) {
        return ResponseEntity.ok(ApiResponse.ok(
                catalog.list(projectId, principal.subject(), principal.isAdmin()),
                ProjectMessageCode.REPOSITORY_LIST_FETCHED));
    }

    @DeleteMapping("/{sourceKey}")
    @Operation(summary = "Delete a secondary repository source and revoke its grants (owner or admin only)")
    public ResponseEntity<Void> deleteRepository(
            @CurrentUser(required = true) UserPrincipal principal,
            @PathVariable UUID projectId,
            @PathVariable String sourceKey) {
        catalog.deleteRepository(projectId, sourceKey, principal.subject(), principal.isAdmin());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{sourceKey}/grants")
    @Operation(summary = "Grant a principal access to a repository source in an environment (owner or admin only)")
    public ResponseEntity<ApiResponse<RepositoryGrant>> grant(
            @CurrentUser(required = true) UserPrincipal principal,
            @PathVariable UUID projectId,
            @PathVariable String sourceKey,
            @Valid @RequestBody GrantRequest request) {
        var grant = catalog.grant(projectId, sourceKey, request.environment(), request.principal(),
                principal.subject(), principal.isAdmin());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(grant, ProjectMessageCode.GRANT_ASSIGNED));
    }

    @GetMapping("/{sourceKey}/grants")
    @Operation(summary = "List grants for a repository source (owner or admin only)")
    public ResponseEntity<ApiResponse<List<RepositoryGrant>>> listGrants(
            @CurrentUser(required = true) UserPrincipal principal,
            @PathVariable UUID projectId,
            @PathVariable String sourceKey) {
        return ResponseEntity.ok(ApiResponse.ok(
                catalog.listGrants(projectId, sourceKey, principal.subject(), principal.isAdmin()),
                ProjectMessageCode.GRANT_LIST_FETCHED));
    }

    @DeleteMapping("/{sourceKey}/grants")
    @Operation(summary = "Revoke a principal's grant for a repository source in an environment (owner or admin only)")
    public ResponseEntity<Void> revokeGrant(
            @CurrentUser(required = true) UserPrincipal principal,
            @PathVariable UUID projectId,
            @PathVariable String sourceKey,
            @RequestParam String environment,
            @RequestParam("principal") String targetPrincipal) {
        catalog.revokeGrant(projectId, sourceKey, environment, targetPrincipal,
                principal.subject(), principal.isAdmin());
        return ResponseEntity.noContent().build();
    }
}
