package com.source2deploy.projectservice.application.port.input;

import com.source2deploy.common.web.request.PageQuery;
import com.source2deploy.common.web.response.PageResponse;
import com.source2deploy.projectservice.application.dto.ProjectDto;
import com.source2deploy.projectservice.domain.model.ProjectStatus;

import java.util.UUID;

public interface GetProjectUseCase {

    ProjectDto getProjectById(UUID id, String actorSubject, boolean actorAdmin);

    PageResponse<ProjectDto> listProjects(String actorSubject, boolean actorAdmin,
                                          ProjectStatus status, String keyword, PageQuery pageQuery);
}
