package com.source2deploy.sourceservice.domain.repository;

import com.source2deploy.sourceservice.domain.model.SourceRepo;

import java.util.Optional;
import java.util.UUID;

public interface SourceRepoRepository {
    SourceRepo save(SourceRepo repo);
    Optional<SourceRepo> findById(UUID id);
    Optional<SourceRepo> findByProjectId(UUID projectId);
    Optional<SourceRepo> findByRepositoryUrl(String repositoryUrl);
}
