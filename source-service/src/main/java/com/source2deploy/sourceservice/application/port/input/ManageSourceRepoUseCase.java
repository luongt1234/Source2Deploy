package com.source2deploy.sourceservice.application.port.input;

import com.source2deploy.sourceservice.application.dto.SourceRepoDto;
import com.source2deploy.sourceservice.domain.model.SourceProvider;

import java.util.UUID;

public interface ManageSourceRepoUseCase {

    SourceRepoDto registerOrUpdate(
            UUID projectId,
            SourceProvider provider,
            String repositoryUrl,
            String defaultBranch,
            UUID githubConnectionId,
            boolean autoSyncEnabled
    );

    SourceRepoDto getByProjectId(UUID projectId);

    SourceRepoDto updateSyncSettings(
            UUID projectId,
            String defaultBranch,
            UUID githubConnectionId,
            boolean autoSyncEnabled
    );
}
