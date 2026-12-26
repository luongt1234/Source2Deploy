package com.source2deploy.event.build;

import com.source2deploy.event.manifest.ServiceDefinition;

import java.util.Objects;
import java.util.UUID;

/** Present only for jobs from an approved release. The existing job/child/stage IDs identify an attempt. */
public record BuildGroupRef(UUID releaseGroupId, String serviceKey, long manifestVersion, UUID sourceSnapshotId) {
    public BuildGroupRef {
        Objects.requireNonNull(releaseGroupId, "releaseGroupId");
        Objects.requireNonNull(sourceSnapshotId, "sourceSnapshotId");
        ServiceDefinition.validateKey(serviceKey);
        if (manifestVersion < 1) throw new IllegalArgumentException("Invalid manifest version");
    }

    /** Strict canonical names prevent two service keys collapsing onto the same registry path. */
    public String repository(String prefix, UUID projectId) {
        if (prefix == null || !prefix.matches("[a-z0-9]+([._-][a-z0-9]+)*"))
            throw new IllegalArgumentException("Invalid repository prefix");
        return prefix + "/" + projectId + "/" + serviceKey;
    }

    public static boolean trusted(String pin, UUID projectId, String commit) {
        if (pin == null || pin.isBlank() || projectId == null
                || commit == null || !commit.matches("(?i)[a-f0-9]{40}([a-f0-9]{24})?")) return false;
        String expected = projectId + "@" + commit;
        for (String entry : pin.split(",")) {
            if (expected.equalsIgnoreCase(entry.trim())) return true;
        }
        return false;
    }

    public static String tag(String commit, UUID job) {
        if (commit == null || !commit.matches("(?i)[a-f0-9]{40}([a-f0-9]{24})?"))
            throw new IllegalArgumentException("Expected a resolved commit");
        return "sha-" + commit.substring(0, 12).toLowerCase(java.util.Locale.ROOT) + "-job-" + job;
    }

    public void requireAttempt(UUID buildJobId, UUID deploymentId, UUID stageExecutionId) {
        Objects.requireNonNull(buildJobId, "buildJobId");
        Objects.requireNonNull(deploymentId, "deploymentId");
        Objects.requireNonNull(stageExecutionId, "stageExecutionId");
    }
}
