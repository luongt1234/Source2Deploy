package com.source2deploy.projectservice.presentation.request;

import jakarta.validation.constraints.Size;

public record UpdateProjectRequest(
        @Size(min = 2, max = 100, message = "{project.validation.name.size}")
        String name,

        @Size(max = 1000, message = "{project.validation.description.size}")
        String description,

        @Size(max = 100)
        String defaultBranch
) {}
