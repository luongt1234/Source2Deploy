package com.source2deploy.sourceservice.presentation.request;

import java.util.UUID;

public record UpdateSourceRepoSyncRequest(
        String defaultBranch,
        UUID githubConnectionId,
        boolean autoSyncEnabled
) {}
