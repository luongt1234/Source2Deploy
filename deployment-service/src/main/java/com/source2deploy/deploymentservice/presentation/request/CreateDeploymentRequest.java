package com.source2deploy.deploymentservice.presentation.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.util.Map;
import java.util.UUID;

public record CreateDeploymentRequest(
        @NotNull(message = "{deployment.validation.project_id.required}")
        UUID projectId,

        @NotBlank(message = "{deployment.validation.repository_url.required}")
        String repositoryUrl,

        String branch,
        String commitHash,
        String environment,
        Map<String, String> environmentVariables
) {}
