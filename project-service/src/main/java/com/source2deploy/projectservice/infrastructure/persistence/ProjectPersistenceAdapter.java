package com.source2deploy.projectservice.infrastructure.persistence;

import com.source2deploy.projectservice.domain.model.Project;
import com.source2deploy.projectservice.domain.model.ProjectStatus;
import com.source2deploy.projectservice.domain.repository.ProjectRepository;
import com.source2deploy.projectservice.infrastructure.persistence.entity.ProjectJpaEntity;
import com.source2deploy.projectservice.infrastructure.persistence.repository.SpringDataProjectRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
public class ProjectPersistenceAdapter implements ProjectRepository {

    private final SpringDataProjectRepository springDataRepository;

    public ProjectPersistenceAdapter(SpringDataProjectRepository springDataRepository) {
        this.springDataRepository = springDataRepository;
    }

    @Override
    public Project save(Project project) {
        ProjectJpaEntity entity = toEntity(project);
        ProjectJpaEntity saved = springDataRepository.saveAndFlush(entity);
        return toDomain(saved);
    }

    @Override
    public Optional<Project> findById(UUID id) {
        return springDataRepository.findById(id).map(this::toDomain);
    }

    @Override
    public List<Project> findAll() {
        return springDataRepository.findAll().stream().map(this::toDomain).toList();
    }

    @Override
    public ProjectPage findAccessiblePage(String subject, boolean admin, ProjectStatus status,
                                          String keyword, int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(Math.max(1, size), 100);
        String statusValue = status == null ? null : status.name();
        String normalizedKeyword = (keyword == null || keyword.isBlank()) ? null : keyword.trim();
        Page<ProjectJpaEntity> result = springDataRepository.findAccessible(
                subject, admin, statusValue, normalizedKeyword, PageRequest.of(safePage, safeSize));
        List<Project> items = result.getContent().stream().map(this::toDomain).toList();
        return new ProjectPage(items, safePage, safeSize, result.getTotalElements());
    }

    @Override
    public boolean existsByOwnerAndNameIgnoreCase(String ownerSubject, String name) {
        return springDataRepository.existsByOwnerSubjectAndNameIgnoreCase(ownerSubject, name);
    }

    @Override
    public boolean existsByOwnerAndNameIgnoreCaseAndIdNot(String ownerSubject, String name, UUID excludeId) {
        return springDataRepository.existsByOwnerSubjectAndNameIgnoreCaseAndIdNot(ownerSubject, name, excludeId);
    }

    @Override
    public void deleteById(UUID id) {
        springDataRepository.deleteById(id);
    }

    private ProjectJpaEntity toEntity(Project domain) {
        return new ProjectJpaEntity(
                domain.getId(),
                domain.getOwnerSubject(),
                domain.getName(),
                domain.getDescription(),
                domain.getRepositoryUrl(),
                domain.getDefaultBranch(),
                domain.getStatus(),
                domain.getGithubConnectionId(),
                domain.getCreatedAt(),
                domain.getUpdatedAt(),
                domain.getVersion()
        );
    }

    private Project toDomain(ProjectJpaEntity entity) {
        return new Project(
                entity.getId(),
                entity.getOwnerSubject(),
                entity.getName(),
                entity.getDescription(),
                entity.getRepositoryUrl(),
                entity.getDefaultBranch(),
                entity.getStatus(),
                entity.getGithubConnectionId(),
                entity.getCreatedAt(),
                entity.getUpdatedAt(),
                entity.getVersion()
        );
    }
}
