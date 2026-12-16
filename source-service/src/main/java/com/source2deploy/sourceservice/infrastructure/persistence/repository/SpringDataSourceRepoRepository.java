package com.source2deploy.sourceservice.infrastructure.persistence.repository;

import com.source2deploy.sourceservice.infrastructure.persistence.entity.SourceRepositoryJpaEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface SpringDataSourceRepoRepository extends JpaRepository<SourceRepositoryJpaEntity, UUID> {
    Optional<SourceRepositoryJpaEntity> findByProjectId(UUID projectId);
    Optional<SourceRepositoryJpaEntity> findByRepositoryUrl(String repositoryUrl);
}
