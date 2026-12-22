package com.source2deploy.buildservice.presentation.controller;

import com.source2deploy.buildservice.application.service.BuildAccess;
import com.source2deploy.buildservice.application.service.RegistryApplicationService;
import com.source2deploy.common.web.response.ApiResponse;
import com.source2deploy.security.GatewayHop;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/registry/images")
@Tag(name = "Container Images", description = "Endpoints for container image metadata")
public class RegistryController {

    private final RegistryApplicationService service;

    private final BuildAccess access;

    public RegistryController(RegistryApplicationService service, BuildAccess access) {
        this.access = access;
        this.service = service;
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get container image details")
    public ResponseEntity<ApiResponse<Details>> getImage(
            @PathVariable UUID id,
            @RequestHeader(value = GatewayHop.SUBJECT_HEADER, required = false) String subject) {
        var item = service.getImageById(id);
        var info = access.check(id, subject);
        var data =
                new Details(
                        item.getId(),
                        item.getProjectId(),
                        item.getDeploymentId(),
                        item.getRepositoryName(),
                        item.getImageTag(),
                        item.getImageDigest(),
                        item.getFullImageUrl(),
                        item.getSizeBytes(),
                        info.mode(),
                        item.getCreatedAt());
        return ResponseEntity.ok(ApiResponse.ok(data));
    }

    public record Details(
            UUID id,
            UUID projectId,
            UUID deploymentId,
            String repositoryName,
            String imageTag,
            String imageDigest,
            String fullImageUrl,
            Long sizeBytes,
            String mode,
            java.time.Instant createdAt) {}
}
