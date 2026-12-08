package com.source2deploy.analyzerservice.presentation.controller;

import com.source2deploy.analyzerservice.application.service.AnalysisApplicationService;
import com.source2deploy.analyzerservice.domain.model.AnalysisJob;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/analyzer/jobs")
@Tag(name = "Analyzer Jobs", description = "Endpoints for checking and manually triggering repository analysis jobs")
public class AnalysisJobController {

    private final AnalysisApplicationService service;

    public AnalysisJobController(AnalysisApplicationService service) {
        this.service = service;
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get analysis job by ID")
    public ResponseEntity<AnalysisJob> getJob(@PathVariable UUID id) {
        return ResponseEntity.ok(service.getJobById(id));
    }

    @PostMapping("/trigger")
    @Operation(summary = "Manually trigger repository snapshot analysis",
            description = "Analyzes an immutable snapshot for inspection without advancing deployment workflow stages")
    public ResponseEntity<AnalysisJob> triggerAnalysis(@RequestBody Map<String, String> request) {
        UUID projectId = parseRequiredUuid(request.get("projectId"), "projectId");
        UUID deploymentId = parseOptionalUuid(request.get("deploymentId"));
        UUID sourceSnapshotId = parseOptionalUuid(request.get("sourceSnapshotId"));
        String repositoryUrl = request.get("repositoryUrl");
        String branch = request.get("branch");
        String commitHash = request.get("commitHash");
        String storagePath = request.get("storagePath");
        String appRoot = request.get("appRoot");

        AnalysisJob job = service.triggerManualAnalysis(new AnalysisApplicationService.ManualAnalysisCommand(
                deploymentId,
                projectId,
                sourceSnapshotId,
                repositoryUrl,
                branch,
                commitHash,
                storagePath,
                appRoot
        ));
        return ResponseEntity.ok(job);
    }

    private UUID parseRequiredUuid(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " is required");
        }
        return UUID.fromString(value.trim());
    }

    private UUID parseOptionalUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return UUID.fromString(value.trim());
    }
}
