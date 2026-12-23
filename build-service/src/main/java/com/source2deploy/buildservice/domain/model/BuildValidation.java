package com.source2deploy.buildservice.domain.model;

import com.source2deploy.event.analysis.BuildPlanDto;
import com.source2deploy.event.analysis.BuildPlanMode;
import com.source2deploy.event.build.BuildRequestedEvent;

public final class BuildValidation {
    private BuildValidation() {}

    public static String error(BuildRequestedEvent cmd, boolean real) {
        if (cmd.sourceSnapshotId() == null || blank(cmd.storagePath()))
            return "SNAPSHOT_PATH_MISSING";
        if (real
                && (cmd.archiveChecksum() == null
                        || !cmd.archiveChecksum().matches("[a-fA-F0-9]{64}")
                        || cmd.sizeBytes() == null
                        || cmd.sizeBytes() <= 0)) return "SNAPSHOT_INTEGRITY_MISSING";
        var plan = cmd.buildPlan();
        if (plan == null) return relative(cmd.dockerfilePath()) ? null : "BUILD_PLAN_MISSING";
        if (plan.schemaVersion() != BuildPlanDto.CURRENT_SCHEMA_VERSION
                || plan.mode() == null
                || !cmd.sourceSnapshotId().equals(plan.sourceSnapshotId())
                || !relative(plan.appRoot())
                || !relative(plan.buildContext())
                || plan.targetPort() < 1
                || plan.targetPort() > 65535) return "BUILD_PLAN_INVALID";
        if (!plan.buildContext().equals(plan.appRoot())) {
            if (plan.mode() != BuildPlanMode.EXISTING_DOCKERFILE)
                return "GENERATED_CONTEXT_REQUIRES_DOCKERFILE";
            if (!plan.buildContext().equals(".") && !plan.appRoot().startsWith(plan.buildContext() + "/"))
                return "BUILD_CONTEXT_INVALID";
        }
        if (plan.mode() == BuildPlanMode.EXISTING_DOCKERFILE) {
            return relative(plan.dockerfilePath()) && plan.buildConfiguration() == null
                    ? null
                    : "DOCKERFILE_INVALID";
        }
        var config = plan.buildConfiguration();
        if (plan.dockerfilePath() != null
                || config == null
                || blank(config.baseImage())
                || blank(config.buildCommand())
                || blank(config.runCommand())
                || config.targetPort() != plan.targetPort()) return "BUILD_CONFIG_INVALID";
        return null;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static boolean relative(String path) {
        return !blank(path)
                && !path.startsWith("/")
                && !path.contains("\\")
                && !path.contains(":")
                && path.chars().noneMatch(Character::isISOControl)
                && !java.util.Arrays.asList(path.split("/")).contains("..");
    }
}
