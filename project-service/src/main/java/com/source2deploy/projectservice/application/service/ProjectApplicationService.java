package com.source2deploy.projectservice.application.service;

import com.source2deploy.common.exception.ConflictException;
import com.source2deploy.common.exception.ForbiddenException;
import com.source2deploy.common.web.request.PageQuery;
import com.source2deploy.common.web.response.PageResponse;
import com.source2deploy.projectservice.application.command.CreateProjectCommand;
import com.source2deploy.projectservice.application.command.UpdateProjectCommand;
import com.source2deploy.projectservice.application.dto.ProjectDto;
import com.source2deploy.projectservice.application.port.input.CreateProjectUseCase;
import com.source2deploy.projectservice.application.port.input.GetProjectUseCase;
import com.source2deploy.projectservice.application.port.input.ManageProjectUseCase;
import com.source2deploy.projectservice.application.port.output.ProjectEventPublisherPort;
import com.source2deploy.projectservice.domain.exception.ProjectMessageCode;
import com.source2deploy.projectservice.domain.exception.ProjectNotFoundException;
import com.source2deploy.projectservice.domain.model.Project;
import com.source2deploy.projectservice.domain.model.ProjectStatus;
import com.source2deploy.projectservice.domain.repository.ProjectRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

/**
 * Coordinates project lifecycle operations with ownership enforcement, per-owner uniqueness,
 * primary repository/grant bootstrapping, and transactional outbox publishing.
 */
@Transactional
public class ProjectApplicationService implements CreateProjectUseCase, GetProjectUseCase, ManageProjectUseCase {

    private final ProjectRepository projectRepository;
    private final ProjectEventPublisherPort eventPublisherPort;
    private final ProjectRepositoryCatalog repositoryCatalog;
    private final List<String> defaultGrantEnvironments;

    public ProjectApplicationService(ProjectRepository projectRepository,
                                     ProjectEventPublisherPort eventPublisherPort,
                                     ProjectRepositoryCatalog repositoryCatalog,
                                     List<String> defaultGrantEnvironments) {
        this.projectRepository = projectRepository;
        this.eventPublisherPort = eventPublisherPort;
        this.repositoryCatalog = repositoryCatalog;
        this.defaultGrantEnvironments = defaultGrantEnvironments == null ? List.of() : List.copyOf(defaultGrantEnvironments);
    }

    @Override
    public ProjectDto createProject(CreateProjectCommand command) {
        String owner = command.ownerSubject();
        if (projectRepository.existsByOwnerAndNameIgnoreCase(owner, command.name().trim())) {
            throw new ConflictException(ProjectMessageCode.PROJECT_NAME_CONFLICT, command.name().trim());
        }

        Project project = Project.create(
                owner,
                command.name(),
                command.description(),
                command.repositoryUrl(),
                command.defaultBranch(),
                command.githubConnectionId()
        );

        Project savedProject;
        try {
            savedProject = projectRepository.save(project);
        } catch (DataIntegrityViolationException ex) {
            throw new ConflictException(ProjectMessageCode.PROJECT_NAME_CONFLICT, project.getName());
        }

        repositoryCatalog.initializePrimaryRepository(
                savedProject.getId(),
                command.primarySourceKey(),
                savedProject.getRepositoryUrl(),
                savedProject.getDefaultBranch(),
                savedProject.getGithubConnectionId(),
                savedProject.getOwnerSubject(),
                defaultGrantEnvironments
        );
        eventPublisherPort.publishProjectCreated(savedProject);

        return ProjectDto.fromDomain(savedProject);
    }

    @Override
    @Transactional(readOnly = true)
    public ProjectDto getProjectById(UUID id, String actorSubject, boolean actorAdmin) {
        Project project = projectRepository.findById(id)
                .orElseThrow(() -> new ProjectNotFoundException(id));
        if (!actorAdmin && !project.isOwnedBy(actorSubject) && !repositoryCatalog.hasAnyGrant(id, actorSubject)) {
            throw new ForbiddenException(ProjectMessageCode.PROJECT_FORBIDDEN);
        }
        return ProjectDto.fromDomain(project);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResponse<ProjectDto> listProjects(String actorSubject, boolean actorAdmin,
                                                 ProjectStatus status, String keyword, PageQuery pageQuery) {
        PageQuery query = pageQuery != null ? pageQuery : new PageQuery(0, 20, null, null);
        ProjectRepository.ProjectPage page = projectRepository.findAccessiblePage(
                actorSubject, actorAdmin, status, keyword, query.resolvedPage(), query.resolvedSize());
        List<ProjectDto> items = page.items().stream().map(ProjectDto::fromDomain).toList();
        return PageResponse.of(items, page.page(), page.size(), page.totalElements());
    }

    @Override
    public ProjectDto updateProject(UpdateProjectCommand command) {
        Project project = projectRepository.findById(command.projectId())
                .orElseThrow(() -> new ProjectNotFoundException(command.projectId()));
        requireOwnerOrAdmin(project, command.actorSubject(), command.actorAdmin());
        if (project.isArchived()) {
            throw new ConflictException(ProjectMessageCode.PROJECT_ARCHIVED);
        }

        if (command.name() != null) {
            String trimmedName = command.name().trim();
            if (projectRepository.existsByOwnerAndNameIgnoreCaseAndIdNot(
                    project.getOwnerSubject(), trimmedName, project.getId())) {
                throw new ConflictException(ProjectMessageCode.PROJECT_NAME_CONFLICT, trimmedName);
            }
        }

        project.updateDetails(command.name(), command.description(), command.defaultBranch());

        Project saved;
        try {
            saved = projectRepository.save(project);
        } catch (DataIntegrityViolationException ex) {
            throw new ConflictException(ProjectMessageCode.PROJECT_NAME_CONFLICT, project.getName());
        }

        if (command.defaultBranch() != null && !command.defaultBranch().isBlank()) {
            repositoryCatalog.syncPrimaryBranch(saved.getId(), saved.getRepositoryUrl(), saved.getDefaultBranch());
        }
        eventPublisherPort.publishProjectUpdated(saved);
        return ProjectDto.fromDomain(saved);
    }

    @Override
    public ProjectDto archiveProject(UUID projectId, String actorSubject, boolean actorAdmin) {
        Project project = projectRepository.findById(projectId)
                .orElseThrow(() -> new ProjectNotFoundException(projectId));
        requireOwnerOrAdmin(project, actorSubject, actorAdmin);
        if (!project.archive()) {
            return ProjectDto.fromDomain(project);
        }
        Project saved = projectRepository.save(project);
        repositoryCatalog.revokeAllGrantsForProject(saved.getId());
        eventPublisherPort.publishProjectArchived(saved);
        return ProjectDto.fromDomain(saved);
    }

    private static void requireOwnerOrAdmin(Project project, String actorSubject, boolean actorAdmin) {
        if (!actorAdmin && !project.isOwnedBy(actorSubject)) {
            throw new ForbiddenException(ProjectMessageCode.PROJECT_FORBIDDEN);
        }
    }
}
