package com.source2deploy.projectservice.domain.repository;

import com.source2deploy.projectservice.domain.model.Project;
import com.source2deploy.projectservice.domain.model.ProjectStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Pure Domain Repository Interface - Defined in Domain layer.
 * Implemented by Infrastructure layer.
 */
public interface ProjectRepository {

    record ProjectPage(List<Project> items, int page, int size, long totalElements) {}

    Project save(Project project);

    Optional<Project> findById(UUID id);

    List<Project> findAll();

    ProjectPage findAccessiblePage(String subject, boolean admin, ProjectStatus status,
                                   String keyword, int page, int size);

    boolean existsByOwnerAndNameIgnoreCase(String ownerSubject, String name);

    boolean existsByOwnerAndNameIgnoreCaseAndIdNot(String ownerSubject, String name, UUID excludeId);

    void deleteById(UUID id);
}
