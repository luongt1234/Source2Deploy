package com.source2deploy.projectservice.application.port.input;

import com.source2deploy.projectservice.application.command.UpdateProjectCommand;
import com.source2deploy.projectservice.application.dto.ProjectDto;

import java.util.UUID;

public interface ManageProjectUseCase {

    ProjectDto updateProject(UpdateProjectCommand command);

    ProjectDto archiveProject(UUID projectId, String actorSubject, boolean actorAdmin);
}
