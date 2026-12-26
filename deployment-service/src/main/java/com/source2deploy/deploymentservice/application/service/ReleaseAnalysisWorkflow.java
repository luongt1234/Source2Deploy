package com.source2deploy.deploymentservice.application.service;

import com.source2deploy.deploymentservice.application.port.output.DeploymentOutboxPort;
import com.source2deploy.deploymentservice.domain.model.ReleaseGroup;
import com.source2deploy.deploymentservice.domain.model.ReleaseGroup.GroupSource;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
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
        var poly = store.sourceByFetchDeployment(event.deploymentId()).orElse(null);
        if (poly != null) {
            fetchedPolyrepo(poly, event);
            return;
        }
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

    private void fetchedPolyrepo(GroupSource src, SourceFetchedEvent event) {
        var g = store.lockGroup(src.releaseGroupId()).orElse(null);
        if (g == null || (g.status() != FETCHING_SOURCE && g.status() != ANALYZING)) return;
        if (!"FETCHING_SOURCE".equals(src.status()) || !src.stageId().equals(event.stageExecutionId())
                || !src.fetchCommandId().equals(event.sourceSnapshotId()) || !g.projectId().equals(event.projectId()))
            return;
        var now = clock.instant();
        if (event.expiresAt() == null || !event.expiresAt().isAfter(now)) {
            failPolyrepo(g, src, "SNAPSHOT_EXPIRED");
            return;
        }
        ManifestSource source;
        try {
            if (event.sizeBytes() == null || event.storagePath() == null || event.storagePath().isBlank()
                    || event.storagePath().length() > 512 || !src.repositoryUrl().equals(event.repositoryUrl())
                    || !src.branch().equals(event.branch())
                    || (src.requestedCommitHash() != null && !src.requestedCommitHash().equalsIgnoreCase(event.commitHash())))
                throw new IllegalArgumentException("Source mismatch");
            source = new ManifestSource(g.projectId(), event.sourceSnapshotId(), event.commitHash(),
                    event.archiveChecksum(), event.sizeBytes());
        } catch (IllegalArgumentException invalid) {
            failPolyrepo(g, src, "INVALID_SNAPSHOT");
            return;
        }
        var ref = new ManifestAnalysisRef(UUID.randomUUID(), g.id(), src.fetchDeploymentId(), UUID.randomUUID());
        store.sourceAnalyzing(src, event, ref, now.plus(timeout));
        if (g.status() == FETCHING_SOURCE && store.sources(g.id()).stream().noneMatch(s -> "FETCHING_SOURCE".equals(s.status()))) {
            store.transition(g, ANALYZING, null);
        }
        outbox.enqueueManifestAnalysis(new ManifestAnalysisRequestedEvent(ref, source, event.storagePath(), now));
    }

    public void failed(SourceFetchFailedEvent event) {
        var poly = store.sourceByFetchDeployment(event.deploymentId()).orElse(null);
        if (poly != null) {
            var g = store.lockGroup(poly.releaseGroupId()).orElse(null);
            if (g != null && (g.status() == FETCHING_SOURCE || g.status() == ANALYZING)
                    && "FETCHING_SOURCE".equals(poly.status())
                    && poly.stageId().equals(event.stageExecutionId())
                    && poly.fetchCommandId().equals(event.sourceSnapshotId())
                    && g.projectId().equals(event.projectId())) {
                failPolyrepo(g, poly, safeError(event.errorCode()));
            }
            return;
        }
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
        var poly = store.sourceByFetchDeployment(ref.deploymentId()).orElse(null);
        if (poly != null) {
            proposedPolyrepo(poly, event);
            return;
        }
        var g = store.lockCoordinator(ref.deploymentId()).orElse(null);
        if (g == null || !current(g, ref, event.draft().source()) || event.draft().manifestVersion() != 1) return;
        if (!clock.instant().isBefore(g.snapshotExpiresAt())) {
            store.transition(g, FAILED, "SNAPSHOT_EXPIRED");
            return;
        }
        store.propose(g, event);
    }

    private void proposedPolyrepo(GroupSource src, ManifestProposedEvent event) {
        var ref = event.analysis();
        var g = store.lockGroup(src.releaseGroupId()).orElse(null);
        if (g == null || (g.status() != FETCHING_SOURCE && g.status() != ANALYZING)) return;
        if (!"ANALYZING".equals(src.status()) || !g.id().equals(ref.releaseGroupId())
                || !src.stageId().equals(ref.stageExecutionId())
                || !src.analysisCommandId().equals(ref.commandId())
                || !src.manifestSource(g.projectId()).equals(event.draft().source())
                || event.draft().manifestVersion() != 1) return;

        var now = clock.instant();
        if (src.snapshotExpiresAt() == null || !now.isBefore(src.snapshotExpiresAt())) {
            failPolyrepo(g, src, "SNAPSHOT_EXPIRED");
            return;
        }
        store.sourceProposed(src, event);

        var allSources = store.sources(g.id());
        if (allSources.stream().anyMatch(s -> !"PROPOSED".equals(s.status()))) return;

        // Every repository succeeded with a fresh snapshot; verify none expired while waiting for siblings.
        Instant minExpiry = null;
        for (var s : allSources) {
            if (s.snapshotExpiresAt() == null || !now.isBefore(s.snapshotExpiresAt())) {
                failPolyrepo(g, s, "SNAPSHOT_EXPIRED");
                return;
            }
            if (minExpiry == null || s.snapshotExpiresAt().isBefore(minExpiry)) {
                minExpiry = s.snapshotExpiresAt();
            }
        }

        // Merge all per-repository proposals atomically into one unified multi-snapshot manifest.
        var manifestSources = new LinkedHashMap<String, ManifestSource>();
        var mergedServices = new ArrayList<ServiceDefinition>();
        var mergedFindings = new ArrayList<ManifestProposedEvent.Finding>();
        var mergedFingerprints = new TreeMap<String, String>();
        var seenKeys = new HashSet<String>();

        for (var s : allSources) {
            ManifestSource ms = s.manifestSource(g.projectId());
            manifestSources.put(s.sourceKey(), ms);
            var perRepo = store.decodeProposal(s.proposalJson());
            var repoServices = perRepo.draft().services();
            boolean renameSingleApp = repoServices.size() == 1 && "app".equals(repoServices.getFirst().serviceKey());
            for (var svc : repoServices) {
                String finalKey = renameSingleApp ? s.sourceKey() : svc.serviceKey();
                if (!seenKeys.add(finalKey)) {
                    failPolyrepo(g, s, "DUPLICATE_SERVICE_KEY");
                    return;
                }
                var renamed = finalKey.equals(svc.serviceKey()) ? svc
                        : new ServiceDefinition(finalKey, svc.kind(), svc.buildPlan(), svc.sourceModules(),
                                svc.buildDependsOn(), svc.readyAfter(), svc.visibility(), svc.readiness(),
                                svc.configRefs(), svc.runtimeLinks(), svc.imageInputs());
                mergedServices.add(renamed);
                String fp = perRepo.buildFingerprints().get(svc.serviceKey());
                if (fp != null) mergedFingerprints.put(finalKey, fp);
            }
            for (var f : perRepo.findings()) {
                mergedFindings.add(new ManifestProposedEvent.Finding(
                        s.sourceKey() + ":" + f.appRoot(), f.evidencePath(), f.detector(),
                        f.confidence(), f.warnings(), f.confirmationFields()));
            }
        }

        GroupSource primary = allSources.getFirst();
        var mergedManifest = new DeploymentManifest(DeploymentManifest.CURRENT_SCHEMA_VERSION, 1,
                primary.manifestSource(g.projectId()), mergedServices, manifestSources);
        var groupRef = new ManifestAnalysisRef(UUID.randomUUID(), g.id(), g.coordinatorId(), g.stageId());
        var mergedProposal = new ManifestProposedEvent(groupRef, mergedManifest, mergedFindings, now, mergedFingerprints);
        store.proposePolyrepo(g, mergedProposal, primary, minExpiry);
    }

    public void failed(ManifestAnalysisFailedEvent event) {
        var ref = event.analysis();
        var poly = store.sourceByFetchDeployment(ref.deploymentId()).orElse(null);
        if (poly != null) {
            var g = store.lockGroup(poly.releaseGroupId()).orElse(null);
            if (g != null && (g.status() == FETCHING_SOURCE || g.status() == ANALYZING)
                    && "ANALYZING".equals(poly.status())
                    && g.id().equals(ref.releaseGroupId())
                    && poly.stageId().equals(ref.stageExecutionId())
                    && poly.analysisCommandId().equals(ref.commandId())
                    && poly.manifestSource(g.projectId()).equals(event.source())) {
                failPolyrepo(g, poly, safeError(event.errorCode()));
            }
            return;
        }
        store.lockCoordinator(event.analysis().deploymentId())
                .filter(g -> current(g, event.analysis(), event.source()))
                .ifPresent(g -> store.transition(g, FAILED, safeError(event.errorCode())));
    }

    /** Fails the entire polyrepo group atomically so no sibling or stale snapshot can ever be mixed in. */
    private void failPolyrepo(ReleaseGroup g, GroupSource failedSource, String errorCode) {
        store.sourceFailed(failedSource, errorCode);
        outbox.cancelPendingForDeployment(g.coordinatorId());
        for (var sibling : store.sources(g.id())) {
            outbox.cancelPendingForDeployment(sibling.fetchDeploymentId());
        }
        store.transition(g, FAILED, errorCode);
    }

    private static String safeError(String code) {
        return code != null && code.matches("[A-Z0-9_]{1,100}") ? code : "RELEASE_ANALYSIS_FAILED";
    }

    @Scheduled(fixedDelayString = "${deployment.timeout.poll-interval-ms:30000}")
    public void expire() {
        for (var coordinator : store.timedOut(clock.instant())) {
            var group = store.lockCoordinator(coordinator).orElseThrow();
            outbox.cancelPendingForDeployment(coordinator);
            for (var src : store.sources(group.id())) {
                outbox.cancelPendingForDeployment(src.fetchDeploymentId());
            }
            store.transition(group, FAILED, "STAGE_TIMEOUT");
        }
    }
}
