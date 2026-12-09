package com.source2deploy.deploymentservice.presentation.controller;

import com.source2deploy.common.security.CurrentUser;
import com.source2deploy.common.security.UserPrincipal;
import com.source2deploy.common.web.response.ApiResponse;
import com.source2deploy.deploymentservice.application.command.CreateDeploymentCommand;
import com.source2deploy.deploymentservice.application.dto.DeploymentDto;
import com.source2deploy.deploymentservice.application.port.input.CancelDeploymentUseCase;
import com.source2deploy.deploymentservice.application.port.input.CreateDeploymentUseCase;
import com.source2deploy.deploymentservice.application.port.input.GetDeploymentUseCase;
import com.source2deploy.deploymentservice.domain.exception.DeploymentMessageCode;
import com.source2deploy.deploymentservice.presentation.request.CreateDeploymentRequest;
import com.source2deploy.deploymentservice.presentation.response.DeploymentResponse;
import com.source2deploy.deploymentservice.presentation.response.DeploymentStageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/deployments")
@Tag(name = "Deployments", description = "Endpoints for managing application deployments")
public class DeploymentController {

    private final CreateDeploymentUseCase createDeploymentUseCase;
    private final GetDeploymentUseCase getDeploymentUseCase;
    private final CancelDeploymentUseCase cancelDeploymentUseCase;

    public DeploymentController(CreateDeploymentUseCase createDeploymentUseCase,
                                GetDeploymentUseCase getDeploymentUseCase,
                                CancelDeploymentUseCase cancelDeploymentUseCase) {
        this.createDeploymentUseCase = createDeploymentUseCase;
        this.getDeploymentUseCase = getDeploymentUseCase;
        this.cancelDeploymentUseCase = cancelDeploymentUseCase;
    }

    @PostMapping
    @Operation(summary = "Create deployment", description = "Initiates a new automated deployment workflow")
    public ResponseEntity<ApiResponse<DeploymentResponse>> createDeployment(
            @Valid @RequestBody CreateDeploymentRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestHeader(value = "X-User-Id", required = false) String userIdHeader,
            @CurrentUser UserPrincipal currentUser) {

        String principal = resolvePrincipal(userIdHeader, currentUser);
        CreateDeploymentCommand command = new CreateDeploymentCommand(
                request.projectId(),
                request.repositoryUrl(),
                request.branch(),
                request.commitHash(),
                request.environment(),
                request.environmentVariables(),
                idempotencyKey,
                principal
        );

        CreateDeploymentUseCase.CreateDeploymentResult result = createDeploymentUseCase.createOrReplayDeployment(command);
        HttpStatus status = result.created() ? HttpStatus.CREATED : HttpStatus.OK;
        DeploymentMessageCode messageCode = result.created()
                ? DeploymentMessageCode.DEPLOYMENT_INITIATED
                : DeploymentMessageCode.DEPLOYMENT_REPLAYED;
        return ResponseEntity.status(status)
                .body(ApiResponse.ok(DeploymentResponse.fromDto(result.deployment()), messageCode));
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get deployment by ID")
    public ResponseEntity<ApiResponse<DeploymentResponse>> getDeploymentById(@PathVariable UUID id) {
        DeploymentDto dto = getDeploymentUseCase.getDeploymentById(id);
        return ResponseEntity.ok(ApiResponse.ok(DeploymentResponse.fromDto(dto), DeploymentMessageCode.DEPLOYMENT_FETCHED));
    }

    @GetMapping("/{id}/stages")
    @Operation(summary = "Get deployment stages")
    public ResponseEntity<ApiResponse<List<DeploymentStageResponse>>> getDeploymentStages(@PathVariable UUID id) {
        DeploymentDto dto = getDeploymentUseCase.getDeploymentById(id);
        List<DeploymentStageResponse> stages = dto.stages().stream()
                .map(DeploymentStageResponse::fromDto)
                .toList();
        return ResponseEntity.ok(ApiResponse.ok(stages, DeploymentMessageCode.DEPLOYMENT_STAGES_FETCHED));
    }

    @PostMapping("/{id}/cancel")
    @Operation(summary = "Cancel a running deployment")
    public ResponseEntity<ApiResponse<DeploymentResponse>> cancelDeployment(@PathVariable UUID id) {
        DeploymentDto dto = cancelDeploymentUseCase.cancelDeployment(id);
        return ResponseEntity.ok(ApiResponse.ok(DeploymentResponse.fromDto(dto), DeploymentMessageCode.DEPLOYMENT_CANCELLED));
    }

    private String resolvePrincipal(String userIdHeader, UserPrincipal currentUser) {
        if (currentUser != null && currentUser.subject() != null && !currentUser.subject().isBlank()) {
            return currentUser.subject();
        }
        if (userIdHeader != null && !userIdHeader.isBlank()) {
            return userIdHeader.trim();
        }
        return "anonymous";
    }
}
