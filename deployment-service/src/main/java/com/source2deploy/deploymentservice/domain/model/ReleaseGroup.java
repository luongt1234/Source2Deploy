package com.source2deploy.deploymentservice.domain.model;

import com.source2deploy.event.manifest.ApprovedRelease;
import com.source2deploy.event.manifest.ManifestProposedEvent;
import com.source2deploy.event.manifest.ManifestSource;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record ReleaseGroup(UUID id, UUID coordinatorId, Status status, UUID stageId, UUID fetchCommandId,
                           UUID analysisCommandId, Long manifestVersion, Instant snapshotExpiresAt,
                           String errorCode, UUID projectId, String owner, String environment, String repositoryUrl,
                           String branch, String commitHash, String storagePath, String checksum, Long size) {
    public enum Status { FETCHING_SOURCE, ANALYZING, AWAITING_APPROVAL, APPROVED, BUILDING, BUILD_SUCCEEDED, BUILD_FAILED,
                         CANCEL_REQUESTED, CANCELLED, FAILED, COMPLETED }

    public ManifestSource source() {
        return new ManifestSource(projectId, fetchCommandId, commitHash, checksum, size);
    }

    public record Receipt(UUID id, Status status, Long manifestVersion) {}
    public record Child(UUID deploymentId, String serviceKey, String status, UUID buildJobId,
                        String imageRepository, String imageDigest, String errorCode) {}
    public record Details(UUID id, UUID projectId, String environment, Status status, String errorCode,
                          Instant snapshotExpiresAt, ManifestProposedEvent proposal, ApprovedRelease approval,
                          List<Child> children) {}
}
