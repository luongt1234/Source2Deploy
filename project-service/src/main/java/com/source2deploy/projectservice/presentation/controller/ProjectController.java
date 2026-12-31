package com.source2deploy.projectservice.presentation.controller;

import com.source2deploy.common.security.CurrentUser;
import com.source2deploy.common.security.UserPrincipal;
import com.source2deploy.common.web.request.PageQuery;
import com.source2deploy.common.web.response.ApiResponse;
import com.source2deploy.common.web.response.PageResponse;
import com.source2deploy.projectservice.application.command.CreateProjectCommand;
import com.source2deploy.projectservice.application.command.UpdateProjectCommand;
import com.source2deploy.projectservice.application.dto.ProjectDto;
import com.source2deploy.projectservice.application.port.input.CreateProjectUseCase;
import com.source2deploy.projectservice.application.port.input.GetProjectUseCase;
import com.source2deploy.projectservice.application.port.input.ManageProjectUseCase;
import com.source2deploy.projectservice.application.service.ProjectRepositoryCatalog;
import com.source2deploy.projectservice.domain.exception.ProjectMessageCode;
import com.source2deploy.projectservice.domain.model.ProjectStatus;
import com.source2deploy.projectservice.presentation.request.CreateProjectRequest;
import com.source2deploy.projectservice.presentation.request.UpdateProjectRequest;
import com.source2deploy.projectservice.presentation.response.ProjectResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/projects")
@Tag(name = "Projects", description = "Endpoints for managing Source2Deploy projects")
public class ProjectController {

    private final CreateProjectUseCase createProjectUseCase;
    private final GetProjectUseCase getProjectUseCase;
    private final ManageProjectUseCase manageProjectUseCase;
    private final ProjectRepositoryCatalog repositoryCatalog;

    public ProjectController(CreateProjectUseCase createProjectUseCase,
                             GetProjectUseCase getProjectUseCase,
                             ManageProjectUseCase manageProjectUseCase,
                             ProjectRepositoryCatalog repositoryCatalog) {
        this.createProjectUseCase = createProjectUseCase;
        this.getProjectUseCase = getProjectUseCase;
        this.manageProjectUseCase = manageProjectUseCase;
        this.repositoryCatalog = repositoryCatalog;
    }

    @PostMapping
    @Operation(summary = "Create a new project", description = "Registers a new GitHub repository project and grants default environment access to the owner")
    public ResponseEntity<ApiResponse<ProjectResponse>> createProject(
            @CurrentUser(required = true) UserPrincipal principal,
            @Valid @RequestBody CreateProjectRequest request) {

        CreateProjectCommand command = new CreateProjectCommand(
                principal.subject(),
                request.name(),
                request.description(),
                request.repositoryUrl(),
                request.defaultBranch(),
                request.githubConnectionId(),
                request.primarySourceKey()
        );

        ProjectDto created = createProjectUseCase.createProject(command);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.ok(ProjectResponse.fromDto(created), ProjectMessageCode.PROJECT_CREATED));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get project by ID")
    public ResponseEntity<ApiResponse<ProjectResponse>> getProjectById(
            @CurrentUser(required = true) UserPrincipal principal,
            @PathVariable UUID id) {
        ProjectDto dto = getProjectUseCase.getProjectById(id, principal.subject(), principal.isAdmin());
        return ResponseEntity.ok(ApiResponse.ok(ProjectResponse.fromDto(dto), ProjectMessageCode.PROJECT_FETCHED));
    }

    @GetMapping
    @Operation(summary = "List accessible projects with pagination and optional status/keyword filters")
    public ResponseEntity<ApiResponse<PageResponse<ProjectResponse>>> listProjects(
            @CurrentUser(required = true) UserPrincipal principal,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) ProjectStatus status,
            @RequestParam(required = false) String keyword) {
        PageResponse<ProjectDto> dtoPage = getProjectUseCase.listProjects(
                principal.subject(), principal.isAdmin(), status, keyword, new PageQuery(page, size, null, null));
        PageResponse<ProjectResponse> responsePage = PageResponse.of(
                dtoPage.items().stream().map(ProjectResponse::fromDto).toList(),
                dtoPage.page(),
                dtoPage.size(),
                dtoPage.totalElements()
        );
        return ResponseEntity.ok(ApiResponse.ok(responsePage, ProjectMessageCode.PROJECT_LIST_FETCHED));
    }

    @PatchMapping("/{id}")
    @Operation(summary = "Update project details (owner or admin only)")
    public ResponseEntity<ApiResponse<ProjectResponse>> updateProject(
            @CurrentUser(required = true) UserPrincipal principal,
            @PathVariable UUID id,
            @Valid @RequestBody UpdateProjectRequest request) {
        UpdateProjectCommand command = new UpdateProjectCommand(
                id,
                principal.subject(),
                principal.isAdmin(),
                request.name(),
                request.description(),
                request.defaultBranch()
        );
        ProjectDto updated = manageProjectUseCase.updateProject(command);
        return ResponseEntity.ok(ApiResponse.ok(ProjectResponse.fromDto(updated), ProjectMessageCode.PROJECT_UPDATED));
    }

    @PostMapping("/{id}/archive")
    @Operation(summary = "Archive a project and revoke all active repository grants (owner or admin only)")
    public ResponseEntity<ApiResponse<ProjectResponse>> archiveProject(
            @CurrentUser(required = true) UserPrincipal principal,
            @PathVariable UUID id) {
        ProjectDto archived = manageProjectUseCase.archiveProject(id, principal.subject(), principal.isAdmin());
        return ResponseEntity.ok(ApiResponse.ok(ProjectResponse.fromDto(archived), ProjectMessageCode.PROJECT_ARCHIVED_SUCCESS));
    }

    @PostMapping("/{id}/grants/resync")
    @Operation(summary = "Re-enqueue all repository grants and revocations for downstream reconciliation (owner or admin only)")
    public ResponseEntity<ApiResponse<java.util.Map<String, Integer>>> resyncGrants(
            @CurrentUser(required = true) UserPrincipal principal,
            @PathVariable UUID id) {
        int queued = repositoryCatalog.resyncGrants(id, principal.subject(), principal.isAdmin());
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.ok(java.util.Map.of("queuedEvents", queued), ProjectMessageCode.GRANT_RESYNCED));
    }
}
