package com.source2deploy.projectservice.application.command;

import java.util.UUID;

public record CreateProjectCommand(
        String ownerSubject,
        String name,
        String description,
        String repositoryUrl,
        String defaultBranch,
        UUID githubConnectionId,
        String primarySourceKey
) {
    public CreateProjectCommand(String name, String repositoryUrl, String defaultBranch, UUID githubConnectionId) {
        this("legacy-system", name, null, repositoryUrl, defaultBranch, githubConnectionId, null);
    }
}
