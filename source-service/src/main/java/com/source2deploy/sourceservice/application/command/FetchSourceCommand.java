package com.source2deploy.sourceservice.application.command;

import com.source2deploy.sourceservice.domain.model.SourceProvider;

import java.util.UUID;

public record FetchSourceCommand(
        UUID projectId,
        UUID deploymentId,
        UUID correlationId,
        SourceProvider provider,
        String repositoryUrl,
        String branch,
        String commitHash,
        UUID githubConnectionId
) {
    public FetchSourceCommand(UUID projectId, String repositoryUrl, String branch, String commitHash) {
        this(projectId, null, null, SourceProvider.GITHUB, repositoryUrl, branch, commitHash, null);
    }
}
