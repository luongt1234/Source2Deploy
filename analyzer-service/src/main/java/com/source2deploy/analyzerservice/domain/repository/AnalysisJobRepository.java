package com.source2deploy.analyzerservice.domain.repository;

import com.source2deploy.analyzerservice.domain.model.AnalysisJob;
import com.source2deploy.analyzerservice.domain.model.AnalysisResult;
import com.source2deploy.analyzerservice.domain.model.AnalysisSignal;
import com.source2deploy.analyzerservice.domain.model.AnalysisSourceType;
import com.source2deploy.analyzerservice.domain.model.CandidateApplication;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AnalysisJobRepository {

    AnalysisJob save(AnalysisJob job);

    Optional<AnalysisJob> findById(UUID id);

    Optional<AnalysisJob> findByDeploymentId(UUID deploymentId);

    ClaimResult claimOrGet(ClaimRequest request);

    Optional<AnalysisJob> commitCompleted(UUID jobId,
                                          UUID claimToken,
                                          AnalysisResult result,
                                          UUID terminalEventId,
                                          Instant completedAt);

    Optional<AnalysisJob> commitFailed(UUID jobId,
                                       UUID claimToken,
                                       String errorCode,
                                       String errorMessage,
                                       List<AnalysisSignal> signals,
                                       List<String> warnings,
                                       List<CandidateApplication> candidates,
                                       UUID terminalEventId,
                                       Instant completedAt);

    boolean renewLease(UUID jobId, UUID claimToken, Instant newLeaseExpiresAt);

    enum ClaimOutcome {
        CLAIMED,
        ALREADY_TERMINAL,
        IN_PROGRESS_BY_OTHER
    }

    record ClaimRequest(
            UUID jobId,
            UUID deploymentId,
            UUID stageExecutionId,
            UUID projectId,
            UUID sourceSnapshotId,
            AnalysisSourceType sourceType,
            String repositoryUrl,
            String branch,
            String commitHash,
            String storagePath,
            String requestedAppRoot,
            String ownerId,
            UUID claimToken,
            Instant now,
            Instant leaseExpiresAt
    ) {}

    record ClaimResult(ClaimOutcome outcome, AnalysisJob job) {}
}
