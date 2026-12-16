package com.source2deploy.sourceservice.presentation.request;

import com.source2deploy.sourceservice.domain.model.SourceProvider;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

import java.util.UUID;

public record RegisterSourceRepoRequest(
        SourceProvider provider,

        @NotBlank(message = "{source.validation.repository_url.required}")
        @Pattern(regexp = "^(https://github\\.com/[^/]+/[^/]+|git@github\\.com:[^/]+/[^/]+)(\\.git)?$",
                message = "{source.validation.repository_url.invalid}")
        String repositoryUrl,

        String defaultBranch,
        UUID githubConnectionId,
        boolean autoSyncEnabled
) {}
