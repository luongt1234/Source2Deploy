package com.source2deploy.projectservice.presentation.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record CreateProjectRequest(
        @NotBlank(message = "{project.validation.name.required}")
        @Size(min = 2, max = 100, message = "{project.validation.name.size}")
        String name,

        @Size(max = 1000, message = "{project.validation.description.size}")
        String description,

        @NotBlank(message = "{project.validation.repository_url.required}")
        @Pattern(regexp = "^(https://github\\.com/[^/]+/[^/]+|git@github\\.com:[^/]+/[^/]+)(\\.git)?$",
                message = "{project.validation.repository_url.invalid}")
        String repositoryUrl,

        String defaultBranch,
        UUID githubConnectionId,
        String primarySourceKey
) {}
