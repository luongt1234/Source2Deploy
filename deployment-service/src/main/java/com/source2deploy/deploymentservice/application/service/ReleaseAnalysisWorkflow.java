package com.source2deploy.deploymentservice.application.service;

import com.source2deploy.deploymentservice.application.port.output.DeploymentOutboxPort;
import com.source2deploy.deploymentservice.domain.model.ReleaseGroup;
import com.source2deploy.deploymentservice.infrastructure.persistence.ReleaseStore;
import com.source2deploy.event.manifest.*;
import com.source2deploy.event.source.SourceFetchFailedEvent;
import com.source2deploy.event.source.SourceFetchedEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

import static com.source2deploy.deploymentservice.domain.model.ReleaseGroup.Status.*;

@Service
@Transactional
public class ReleaseAnalysisWorkflow {
    private final ReleaseStore store;
    private final DeploymentOutboxPort outbox;
    private final Clock clock;
    private final Duration timeout;

    public ReleaseAnalysisWorkflow(ReleaseStore store, DeploymentOutboxPort outbox, Clock clock,
                                   @Value("${deployment.timeout.stage-minutes:15}") long minutes) {
        this.store = store;
        this.outbox = outbox;
        this.clock = clock;
        this.timeout = Duration.ofMinutes(minutes);
    }

    private boolean matches(ReleaseGroup g, UUID stage, UUID snapshot, UUID project) {
        return g.status() == FETCHING_SOURCE && g.stageId().equals(stage) && g.fetchCommandId().equals(snapshot)
                && g.projectId().equals(project);
    }

    public void fetched(SourceFetchedEvent event) {
        var g = store.lockCoordinator(event.deploymentId()).orElse(null);
        if (g == null || !matches(g, event.stageExecutionId(), event.sourceSnapshotId(), event.projectId())) return;
        var now = clock.instant();
        if (event.expiresAt() == null || !event.expiresAt().isAfter(now)) {
            store.transition(g, FAILED, "SNAPSHOT_EXPIRED");
            return;
        }
        ManifestSource source;
        try {
            if (event.sizeBytes() == null || event.storagePath() == null || event.storagePath().isBlank()
                    || event.storagePath().length() > 512 || !g.repositoryUrl().equals(event.repositoryUrl())
                    || !g.branch().equals(event.branch())
                    || (g.commitHash() != null && !g.commitHash().equalsIgnoreCase(event.commitHash())))
                throw new IllegalArgumentException("Source mismatch");
            source = new ManifestSource(g.projectId(), event.sourceSnapshotId(), event.commitHash(),
                    event.archiveChecksum(), event.sizeBytes());
        } catch (IllegalArgumentException invalid) {
            store.transition(g, FAILED, "INVALID_SNAPSHOT");
            return;
        }
        var ref = new ManifestAnalysisRef(UUID.randomUUID(), g.id(), g.coordinatorId(), UUID.randomUUID());
        store.analyzing(g, event, ref, now.plus(timeout));
        outbox.enqueueManifestAnalysis(new ManifestAnalysisRequestedEvent(ref, source, event.storagePath(), now));
    }

    public void failed(SourceFetchFailedEvent event) {
        store.lockCoordinator(event.deploymentId())
                .filter(g -> matches(g, event.stageExecutionId(), event.sourceSnapshotId(), event.projectId()))
                .ifPresent(g -> store.transition(g, FAILED, safeError(event.errorCode())));
    }

    private boolean current(ReleaseGroup g, ManifestAnalysisRef ref, ManifestSource source) {
        return g.status() == ANALYZING && g.id().equals(ref.releaseGroupId())
                && g.stageId().equals(ref.stageExecutionId()) && g.analysisCommandId().equals(ref.commandId())
                && g.source().equals(source);
    }

    public void proposed(ManifestProposedEvent event) {
        var ref = event.analysis();
        var g = store.lockCoordinator(ref.deploymentId()).orElse(null);
        if (g == null || !current(g, ref, event.draft().source()) || event.draft().manifestVersion() != 1) return;
        if (!clock.instant().isBefore(g.snapshotExpiresAt())) {
            store.transition(g, FAILED, "SNAPSHOT_EXPIRED");
            return;
        }
        store.propose(g, event);
    }

    public void failed(ManifestAnalysisFailedEvent event) {
        store.lockCoordinator(event.analysis().deploymentId())
                .filter(g -> current(g, event.analysis(), event.source()))
                .ifPresent(g -> store.transition(g, FAILED, safeError(event.errorCode())));
    }

    private static String safeError(String code) {
        return code != null && code.matches("[A-Z0-9_]{1,100}") ? code : "RELEASE_ANALYSIS_FAILED";
    }

    @Scheduled(fixedDelayString = "${deployment.timeout.poll-interval-ms:30000}")
    public void expire() {
        for (var coordinator : store.timedOut(clock.instant())) {
            var group = store.lockCoordinator(coordinator).orElseThrow();
            outbox.cancelPendingForDeployment(coordinator);
            store.transition(group, FAILED, "STAGE_TIMEOUT");
        }
    }
}
