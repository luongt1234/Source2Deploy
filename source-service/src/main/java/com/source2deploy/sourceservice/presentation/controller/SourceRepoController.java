package com.source2deploy.sourceservice.presentation.controller;

import com.source2deploy.common.web.response.ApiResponse;
import com.source2deploy.sourceservice.application.dto.SourceRepoDto;
import com.source2deploy.sourceservice.application.port.input.ManageSourceRepoUseCase;
import com.source2deploy.sourceservice.domain.exception.SourceMessageCode;
import com.source2deploy.sourceservice.presentation.request.RegisterSourceRepoRequest;
import com.source2deploy.sourceservice.presentation.request.UpdateSourceRepoSyncRequest;
import com.source2deploy.sourceservice.presentation.response.SourceRepoResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/sources/repositories")
@Tag(name = "Source Repositories", description = "Manage source repository settings and webhook auto-sync")
public class SourceRepoController {

    private final ManageSourceRepoUseCase manageSourceRepoUseCase;

    public SourceRepoController(ManageSourceRepoUseCase manageSourceRepoUseCase) {
        this.manageSourceRepoUseCase = manageSourceRepoUseCase;
    }

    @GetMapping("/project/{projectId}")
    @Operation(summary = "Get repository configuration by project ID")
    public ResponseEntity<ApiResponse<SourceRepoResponse>> getByProject(@PathVariable UUID projectId) {
        SourceRepoDto dto = manageSourceRepoUseCase.getByProjectId(projectId);
        return ResponseEntity.ok(ApiResponse.ok(SourceRepoResponse.fromDto(dto), SourceMessageCode.SOURCE_REPO_RETRIEVED));
    }

    @PutMapping("/project/{projectId}")
    @Operation(summary = "Register or update repository configuration for a project")
    public ResponseEntity<ApiResponse<SourceRepoResponse>> registerOrUpdate(
            @PathVariable UUID projectId,
            @Valid @RequestBody RegisterSourceRepoRequest request) {
        SourceRepoDto dto = manageSourceRepoUseCase.registerOrUpdate(
                projectId,
                request.provider(),
                request.repositoryUrl(),
                request.defaultBranch(),
                request.githubConnectionId(),
                request.autoSyncEnabled()
        );
        return ResponseEntity.ok(ApiResponse.ok(SourceRepoResponse.fromDto(dto), SourceMessageCode.SOURCE_REPO_SAVED));
    }

    @PatchMapping("/project/{projectId}/sync")
    @Operation(summary = "Update auto-sync, default branch, and Git connection settings")
    public ResponseEntity<ApiResponse<SourceRepoResponse>> updateSyncSettings(
            @PathVariable UUID projectId,
            @RequestBody UpdateSourceRepoSyncRequest request) {
        SourceRepoDto dto = manageSourceRepoUseCase.updateSyncSettings(
                projectId,
                request.defaultBranch(),
                request.githubConnectionId(),
                request.autoSyncEnabled()
        );
        return ResponseEntity.ok(ApiResponse.ok(SourceRepoResponse.fromDto(dto), SourceMessageCode.SOURCE_REPO_SYNC_UPDATED));
    }
}
