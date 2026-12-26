package com.source2deploy.deploymentservice.domain.model;

import com.source2deploy.event.manifest.ApprovedRelease;
import com.source2deploy.event.manifest.GroupRolloutEvent;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.source2deploy.event.manifest.ManifestProposedEvent;
import com.source2deploy.event.manifest.ManifestSource;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.Map;
import java.util.stream.Collectors;
import com.fasterxml.jackson.annotation.JsonProperty;

public record ReleaseGroup(UUID id, UUID coordinatorId, Status status, UUID stageId, UUID fetchCommandId,
                           UUID analysisCommandId, Long manifestVersion, Instant snapshotExpiresAt,
                           String errorCode, UUID projectId, String owner, String environment, String repositoryUrl,
                           String branch, String commitHash, String storagePath, String checksum, Long size) {
    public enum Status { FETCHING_SOURCE, ANALYZING, AWAITING_APPROVAL, APPROVED, BUILDING, BUILD_SUCCEEDED,
                         BUILD_FAILED, PARTIALLY_FAILED, CANCEL_REQUESTED, CANCELLED, FAILED, COMPLETED }

    public ManifestSource source() {
        return new ManifestSource(projectId, fetchCommandId, commitHash, checksum, size);
    }

    public record GroupSource(UUID id, UUID releaseGroupId, String sourceKey, String repositoryUrl, String branch,
                              String requestedCommitHash, UUID fetchDeploymentId, UUID stageId, UUID fetchCommandId,
                              UUID analysisCommandId, String status, String commitHash, String storagePath,
                              String checksum, Long size, Instant snapshotExpiresAt, String proposalJson,
                              String errorCode) {
        public ManifestSource manifestSource(UUID projectId) {
            return new ManifestSource(projectId, fetchCommandId, commitHash, checksum, size);
        }
    }

    public record Receipt(UUID id, Status status, Long manifestVersion,
                          @JsonInclude(JsonInclude.Include.NON_NULL) UUID controlRequestId) {
        public Receipt(UUID id, Status status, Long manifestVersion) {
            this(id,status,manifestVersion,null);
        }
    }
    public record Control(UUID requestId, String operation, long expectedRevision, Instant requestedAt,
                          String outcome, Long decisionRevision) {}
    public record Child(UUID deploymentId, String serviceKey, String status, UUID buildJobId,
                        String imageRepository, String imageDigest, String errorCode, int attempt, List<String> blockedBy) {
        public String image() {
            return imageRepository + "@" + imageDigest;
        }
    }

    public static Map<String, Long> counts(List<Child> children) {
        return children.stream().collect(Collectors.groupingBy(Child::status, Collectors.counting()));
    }

    public static List<String> blockers(List<Child> children) {
        return children.stream().filter(c -> "FAILED".equals(c.status()) || "BLOCKED".equals(c.status()))
                .map(Child::serviceKey).sorted().toList();
    }
    public record Reuse(UUID fromGroupId, Reason reason, List<String> rebuild, Map<String,UUID> reusedJobs) {
        public enum Reason { COMPARED, ROLLOUT, UNTRUSTED, BASELINE_UNAVAILABLE, INPUTS_UNKNOWN, REGISTRY_UNVERIFIED }
        public Reuse {
            rebuild = List.copyOf(rebuild);
            reusedJobs = Map.copyOf(reusedJobs);
        }
    }

    public record Details(UUID id, UUID projectId, String environment, Status status, String errorCode,
                          Instant snapshotExpiresAt, ManifestProposedEvent proposal, ApprovedRelease approval,
                          List<Child> children, @JsonInclude(JsonInclude.Include.NON_NULL) GroupRolloutEvent rollout,
                          @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Control> rolloutControls,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Reuse reuse) {
        public Details {
            if (approval != null) {
                var ready = children.stream().filter(c -> "BUILD_SUCCEEDED".equals(c.status()))
                        .map(Child::serviceKey).collect(Collectors.toSet());
                var inputs = approval.manifest().services().stream()
                        .collect(Collectors.toMap(s -> s.serviceKey(), s -> s.buildDependsOn()));
                children = children.stream().map(c -> {
                    if (!"BLOCKED".equals(c.status()) && !"PENDING".equals(c.status())) return c;
                    var waiting = inputs.get(c.serviceKey()).stream().filter(key -> !ready.contains(key)).toList();
                    return new Child(c.deploymentId(), c.serviceKey(), c.status(), c.buildJobId(),
                            c.imageRepository(), c.imageDigest(), c.errorCode(), c.attempt(), waiting);
                }).toList();
            }
        }

        @JsonProperty
        public Map<String, Long> statusCounts() { return counts(children); }

        @JsonProperty
        public List<String> blockingServices() { return blockers(children); }
    }
}
