package com.source2deploy.analyzerservice.application.service;

import com.source2deploy.analyzerservice.domain.model.BuildConfiguration;
import com.source2deploy.analyzerservice.domain.model.BuildPlan;
import com.source2deploy.event.analysis.BuildConfigurationDto;
import com.source2deploy.event.analysis.BuildPlanDto;
import com.source2deploy.event.analysis.BuildPlanMode;

public final class BuildPlanMapper {
    private BuildPlanMapper() {}

    public static BuildPlanDto toDto(BuildPlan plan) {
        if (plan == null) {
            return null;
        }
        BuildConfiguration cfg = plan.buildConfiguration();
        BuildConfigurationDto cfgDto = cfg != null
                ? new BuildConfigurationDto(
                        cfg.baseImage(),
                        cfg.buildCommand(),
                        cfg.runCommand(),
                        cfg.targetPort(),
                        cfg.buildArgs())
                : null;
        return new BuildPlanDto(
                plan.schemaVersion(),
                plan.sourceSnapshotId(),
                plan.appRoot(),
                plan.buildContext(),
                BuildPlanMode.valueOf(plan.mode().name()),
                plan.dockerfilePath(),
                cfgDto,
                plan.targetPort()
        );
    }
}
