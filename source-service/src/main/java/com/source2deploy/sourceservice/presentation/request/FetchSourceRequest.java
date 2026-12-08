package com.source2deploy.sourceservice.presentation.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.util.UUID;

public record FetchSourceRequest(
        @NotNull(message = "{source.validation.project_id.required}")
        UUID projectId,

        @NotBlank(message = "{source.validation.repository_url.required}")
        @Pattern(regexp = "^(https://github\\.com/[^/]+/[^/]+|git@github\\.com:[^/]+/[^/]+)(\\.git)?$",
                message = "{source.validation.repository_url.invalid}")
        String repositoryUrl,

        String branch,
        String commitHash
) {}
