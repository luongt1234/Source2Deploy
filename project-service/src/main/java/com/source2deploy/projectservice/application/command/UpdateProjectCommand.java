package com.source2deploy.projectservice.application.command;

import java.util.UUID;

public record UpdateProjectCommand(
        UUID projectId,
        String actorSubject,
        boolean actorAdmin,
        String name,
        String description,
        String defaultBranch
) {}
