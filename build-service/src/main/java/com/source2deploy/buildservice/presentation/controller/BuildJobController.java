package com.source2deploy.buildservice.presentation.controller;

import com.source2deploy.buildservice.application.service.BuildAccess;
import com.source2deploy.buildservice.application.service.BuildApplicationService;
import com.source2deploy.common.web.response.ApiResponse;
import com.source2deploy.security.GatewayHop;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/builds")
@Tag(name = "Builds", description = "Endpoints for build jobs")
public class BuildJobController {

    private final BuildApplicationService service;

    private final BuildAccess access;

    public BuildJobController(BuildApplicationService service, BuildAccess access) {
        this.access = access;
        this.service = service;
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get build job details")
    public ResponseEntity<ApiResponse<Details>> getBuild(
            @PathVariable UUID id,
            @RequestHeader(value = GatewayHop.SUBJECT_HEADER, required = false) String subject) {
        var item = service.getJobById(id);
        var info = access.check(id, subject);
        var data =
                new Details(
                        item.getId(),
                        item.getProjectId(),
                        item.getDeploymentId(),
                        item.getStatus(),
                        item.getImageTag(),
                        item.getImageDigest(),
                        item.getBuildDurationMs(),
                        info.errorCode(),
                        info.mode(),
                        info.attempt(),
                        info.owner() == null ? null : item.getBuildLogs(),
                        item.getCreatedAt(),
                        item.getUpdatedAt());
        return ResponseEntity.ok(ApiResponse.ok(data));
    }

    public record Details(
            UUID id,
            UUID projectId,
            UUID deploymentId,
            com.source2deploy.buildservice.domain.model.BuildStatus status,
            String imageTag,
            String imageDigest,
            Long buildDurationMs,
            String errorCode,
            String mode,
            int attempt,
            String buildLogs,
            java.time.Instant createdAt,
            java.time.Instant updatedAt) {}
}
