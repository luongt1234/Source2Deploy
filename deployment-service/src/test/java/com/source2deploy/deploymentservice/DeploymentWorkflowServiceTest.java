package com.source2deploy.deploymentservice;

import com.source2deploy.deploymentservice.application.command.CreateDeploymentCommand;
import com.source2deploy.deploymentservice.application.dto.DeploymentDto;
import com.source2deploy.deploymentservice.application.port.input.CreateDeploymentUseCase;
import com.source2deploy.deploymentservice.application.port.output.DeploymentEventPublisherPort;
import com.source2deploy.deploymentservice.application.port.output.DeploymentInboxPort;
import com.source2deploy.deploymentservice.application.port.output.DeploymentOutboxPort;
import com.source2deploy.deploymentservice.application.port.output.EnvironmentVariablesPort;
import com.source2deploy.deploymentservice.application.port.output.IdempotencyPort;
import com.source2deploy.common.persistence.TransactionPort;
import com.source2deploy.deploymentservice.application.service.DeploymentApplicationService;
import com.source2deploy.deploymentservice.application.service.DeploymentWorkflowService;
import com.source2deploy.deploymentservice.domain.model.Deployment;
import com.source2deploy.deploymentservice.domain.model.DeploymentStage;
import com.source2deploy.deploymentservice.domain.model.DeploymentStatus;
import com.source2deploy.deploymentservice.domain.repository.DeploymentRepository;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.analysis.AnalysisRequestedEvent;
import com.source2deploy.event.build.BuildRequestedEvent;
import com.source2deploy.event.deploy.ApplicationDeployRequestedEvent;
import com.source2deploy.event.infrastructure.InfrastructureRequestedEvent;
import com.source2deploy.event.source.SourceFetchRequestedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

class DeploymentWorkflowServiceTest {

    private InMemoryDeploymentRepo deploymentRepo;
    private InMemoryInbox inbox;
    private InMemoryOutbox outbox;
    private InMemoryIdempotency idempotency;
    private InMemoryEnvVars envVars;
    private MutableClock clock;
    private DeploymentApplicationService appService;
    private DeploymentWorkflowService workflowService;

    @Test
    void imageReferencePinsDigestAndPreservesLegacy() {
        String digest = "sha256:" + "b".repeat(64);
        assertEquals("registry.example/app@" + digest, com.source2deploy.event.build.ImageReference.resolve("registry.example/app", "abc", digest));
        assertEquals("old:tag", com.source2deploy.event.build.ImageReference.resolve(null, "old:tag", null));
        assertThrows(IllegalArgumentException.class, () -> com.source2deploy.event.build.ImageReference.resolve(null, "abc", "invalid"));
    }

    @BeforeEach
    void setUp() {
        deploymentRepo = new InMemoryDeploymentRepo();
        inbox = new InMemoryInbox();
        outbox = new InMemoryOutbox();
        idempotency = new InMemoryIdempotency();
        envVars = new InMemoryEnvVars();
        clock = new MutableClock(Instant.parse("2026-12-01T10:00:00Z"));
        TransactionPort tx = new TransactionPort() {
            @Override
            public <T> T executeInTransaction(Supplier<T> action) {
                return action.get();
            }
        };
        DeploymentEventPublisherPort publisher = new DeploymentEventPublisherPort() {
            @Override
            public void publishDeploymentStarted(Deployment d, Map<String, String> vars) {
                outbox.enqueue(UUID.randomUUID(), d.getId(), null, KafkaTopics.DEPLOYMENT_EVENTS,
                        d.getId().toString(), "DeploymentStartedEvent", vars);
            }
            @Override
            public void publishDeploymentCompleted(Deployment d) {
                outbox.enqueue(UUID.randomUUID(), d.getId(), null, KafkaTopics.DEPLOYMENT_EVENTS,
                        d.getId().toString(), "DeploymentCompletedEvent", d.getLiveUrl());
            }
            @Override
            public void publishDeploymentFailed(Deployment d, String stage, String reason) {
                outbox.enqueue(UUID.randomUUID(), d.getId(), null, KafkaTopics.DEPLOYMENT_EVENTS,
                        d.getId().toString(), "DeploymentFailedEvent", stage + ":" + reason);
            }
        };

        appService = new DeploymentApplicationService(
                deploymentRepo, publisher, outbox, tx, idempotency, envVars, clock, Duration.ofMinutes(15));
        workflowService = new DeploymentWorkflowService(
                deploymentRepo, inbox, outbox, publisher, envVars, tx, clock, Duration.ofMinutes(15));
    }

    @Test
    void shouldPropagateGradleCustomDockerfilePortAndEnvThroughFullPipelineWithoutLeakingSecrets() {
        UUID projectId = UUID.randomUUID();
        String secretSentinel = "SUPER_SECRET_SENTINEL_999";

        CreateDeploymentUseCase.CreateDeploymentResult created = appService.createOrReplayDeployment(
                new CreateDeploymentCommand(
                        projectId,
                        "https://github.com/org/app.git",
                        "main",
                        "commit-a",
                        "staging",
                        Map.of("DB_PASS", secretSentinel),
                        "idem-1",
                        "user-1"
                ));
        assertTrue(created.created());
        UUID deploymentId = created.deployment().id();
        assertEquals(DeploymentStatus.FETCHING_SOURCE, created.deployment().status());

        // Verify raw secret never appears in outbox payloads
        assertFalse(outbox.allPayloadsString().contains(secretSentinel));

        // 1. SourceFetched
        SourceFetchRequestedEvent fetchCmd = outbox.lastPayload(SourceFetchRequestedEvent.class);
        UUID snapshotId = UUID.randomUUID();
        workflowService.handleSourceFetched(UUID.randomUUID(), deploymentId, fetchCmd.stageExecutionId(),
                snapshotId, "commit-a", "s3://bucket/snap.tar.gz", "a".repeat(64), 123L);

        AnalysisRequestedEvent analysisCmd = outbox.lastPayload(AnalysisRequestedEvent.class);
        assertEquals(snapshotId, analysisCmd.sourceSnapshotId());

        // 2. AnalysisCompleted with gradle + custom dockerfile + port 9090
        workflowService.handleAnalysisCompleted(UUID.randomUUID(), deploymentId, analysisCmd.stageExecutionId(),
                UUID.randomUUID(), "gradle", "docker/custom.Dockerfile", 9090);

        BuildRequestedEvent buildCmd = outbox.lastPayload(BuildRequestedEvent.class);
        assertEquals("gradle", buildCmd.buildTool());
        assertEquals("docker/custom.Dockerfile", buildCmd.dockerfilePath());
        assertEquals(snapshotId, buildCmd.sourceSnapshotId());
        assertEquals("a".repeat(64), analysisCmd.archiveChecksum());
        assertEquals(analysisCmd.archiveChecksum(), buildCmd.archiveChecksum());
        assertEquals(123L, buildCmd.sizeBytes());
        assertNotNull(buildCmd.deadlineAt());

        // 3. ImagePushedEvent + BuildCompletedEvent + replay -> only ONE InfrastructureRequestedEvent
        UUID imagePushEventId = UUID.randomUUID();
        workflowService.handleImagePushed(imagePushEventId, deploymentId, "sha256:digest1");
        assertEquals(0, outbox.countByType("InfrastructureRequestedEvent"));

        UUID buildCompletedEventId = UUID.randomUUID();
        workflowService.handleBuildCompleted(buildCompletedEventId, deploymentId, buildCmd.stageExecutionId(),
                buildCmd.buildJobId(), "source2deploy/" + projectId,
                "source2deploy/" + projectId + ":commit-a", "sha256:digest1");
        // Replay duplicate BuildCompletedEvent
        workflowService.handleBuildCompleted(buildCompletedEventId, deploymentId, buildCmd.stageExecutionId(),
                buildCmd.buildJobId(), "source2deploy/" + projectId,
                "source2deploy/" + projectId + ":commit-a", "sha256:digest1");

        assertEquals(1, outbox.countByType("InfrastructureRequestedEvent"));
        InfrastructureRequestedEvent infraCmd = outbox.lastPayload(InfrastructureRequestedEvent.class);
        assertEquals("staging", infraCmd.environment());
        assertEquals(9090, infraCmd.containerPort());

        // 4. InfrastructureReady -> ApplicationDeployRequestedEvent with built image + redacted ref
        workflowService.handleInfrastructureReady(UUID.randomUUID(), deploymentId, infraCmd.stageExecutionId(),
                "arn:cluster", "arn:tg", "app-staging.example.com");

        ApplicationDeployRequestedEvent deployCmd = outbox.lastPayload(ApplicationDeployRequestedEvent.class);
        assertEquals("source2deploy/" + projectId + ":commit-a", deployCmd.imageUrl());
        assertEquals("sha256:digest1", deployCmd.imageDigest());
        assertEquals("staging", deployCmd.environment());
        assertTrue(deployCmd.environmentVariables().get("DB_PASS").startsWith("s2d-secret://"));
        assertFalse(outbox.allPayloadsString().contains(secretSentinel));

        // 5. ReleaseCompleted -> COMPLETED
        UUID releaseId = UUID.randomUUID();
        workflowService.handleReleaseCompleted(UUID.randomUUID(), deploymentId, deployCmd.stageExecutionId(),
                releaseId, "https://app-staging.example.com");

        DeploymentDto finalDto = appService.getDeploymentById(deploymentId);
        assertEquals(DeploymentStatus.COMPLETED, finalDto.status());
        assertEquals(releaseId, finalDto.releaseId());
        assertEquals("https://app-staging.example.com", finalDto.liveUrl());
        assertEquals(5, finalDto.stages().size());
    }

    @Test
    void shouldIsolateTwoInterleavedDeploymentsOnSameProjectWithDifferentCommits() {
        UUID projectId = UUID.randomUUID();
        UUID dep1 = appService.createDeployment(new CreateDeploymentCommand(
                projectId, "https://github.com/org/app", "main", "commit-1", Map.of())).id();
        UUID dep2 = appService.createDeployment(new CreateDeploymentCommand(
                projectId, "https://github.com/org/app", "main", "commit-2", Map.of())).id();

        SourceFetchRequestedEvent cmd1 = outbox.findForDeployment(dep1, SourceFetchRequestedEvent.class);
        SourceFetchRequestedEvent cmd2 = outbox.findForDeployment(dep2, SourceFetchRequestedEvent.class);

        UUID snap1 = UUID.randomUUID();
        UUID snap2 = UUID.randomUUID();
        workflowService.handleSourceFetched(UUID.randomUUID(), dep2, cmd2.stageExecutionId(), snap2, "commit-2", "/s2");
        workflowService.handleSourceFetched(UUID.randomUUID(), dep1, cmd1.stageExecutionId(), snap1, "commit-1", "/s1");

        AnalysisRequestedEvent ana1 = outbox.findForDeployment(dep1, AnalysisRequestedEvent.class);
        AnalysisRequestedEvent ana2 = outbox.findForDeployment(dep2, AnalysisRequestedEvent.class);

        assertEquals(snap1, ana1.sourceSnapshotId());
        assertEquals("commit-1", ana1.commitHash());
        assertEquals(snap2, ana2.sourceSnapshotId());
        assertEquals("commit-2", ana2.commitHash());
    }

    @Test
    void shouldSupportIdempotencyKeyReplayAndRejectDifferentPayloadWith409() {
        UUID projectId = UUID.randomUUID();
        CreateDeploymentCommand first = new CreateDeploymentCommand(
                projectId, "https://github.com/org/app", "main", "c1", "prod", Map.of(), "key-1", "u1");
        CreateDeploymentUseCase.CreateDeploymentResult r1 = appService.createOrReplayDeployment(first);
        CreateDeploymentUseCase.CreateDeploymentResult r2 = appService.createOrReplayDeployment(first);

        assertTrue(r1.created());
        assertFalse(r2.created());
        assertEquals(r1.deployment().id(), r2.deployment().id());

        CreateDeploymentCommand different = new CreateDeploymentCommand(
                projectId, "https://github.com/org/app", "develop", "c1", "prod", Map.of(), "key-1", "u1");
        assertThrows(IllegalStateException.class, () -> appService.createOrReplayDeployment(different));
    }

    @Test
    void shouldHandleCancelBeforeAndAfterDispatchAndTimeoutExpiredStages() {
        UUID projectId = UUID.randomUUID();
        // Cancel before dispatch (outbox still PENDING)
        UUID dep1 = appService.createDeployment(new CreateDeploymentCommand(
                projectId, "https://github.com/org/app", "main", "c1", Map.of())).id();
        DeploymentDto cancelled1 = appService.cancelDeployment(dep1);
        assertEquals(DeploymentStatus.CANCELLED, cancelled1.status());
        // Repeated cancel is idempotent
        assertEquals(DeploymentStatus.CANCELLED, appService.cancelDeployment(dep1).status());

        // Cancel after dispatch -> CANCEL_REQUESTED -> worker completion confirms CANCELLED without next command
        UUID dep2 = appService.createDeployment(new CreateDeploymentCommand(
                projectId, "https://github.com/org/app", "main", "c2", Map.of())).id();
        SourceFetchRequestedEvent cmd2 = outbox.findForDeployment(dep2, SourceFetchRequestedEvent.class);
        outbox.markAllDispatched(dep2);

        DeploymentDto reqCancel = appService.cancelDeployment(dep2);
        assertEquals(DeploymentStatus.CANCEL_REQUESTED, reqCancel.status());

        workflowService.handleSourceFetched(UUID.randomUUID(), dep2, cmd2.stageExecutionId(),
                UUID.randomUUID(), "c2", "/s2");
        assertEquals(DeploymentStatus.CANCELLED, appService.getDeploymentById(dep2).status());
        assertNull(outbox.findForDeploymentOrNull(dep2, AnalysisRequestedEvent.class));

        // Timeout reconciliation
        UUID dep3 = appService.createDeployment(new CreateDeploymentCommand(
                projectId, "https://github.com/org/app", "main", "c3", Map.of())).id();
        clock.advance(Duration.ofMinutes(20));
        int reconciled = workflowService.reconcileExpiredStages();
        assertEquals(1, reconciled);
        DeploymentDto timedOut = appService.getDeploymentById(dep3);
        assertEquals(DeploymentStatus.FAILED, timedOut.status());
        assertEquals("STAGE_TIMEOUT", timedOut.errorCode());
        assertEquals(DeploymentStage.STATUS_TIMED_OUT, timedOut.stages().get(0).status());
    }

    private BuildRequestedEvent startBuild() {
        UUID dep = appService.createDeployment(new CreateDeploymentCommand(
                UUID.randomUUID(), "https://github.com/org/repo", "main", "abc", Map.of())).id();
        var fetch = outbox.lastPayload(SourceFetchRequestedEvent.class);
        workflowService.handleSourceFetched(UUID.randomUUID(), dep, fetch.stageExecutionId(),
                UUID.randomUUID(), "abc", "s3://bucket/key");
        var analysis = outbox.lastPayload(AnalysisRequestedEvent.class);
        workflowService.handleAnalysisCompleted(UUID.randomUUID(), dep, analysis.stageExecutionId(),
                UUID.randomUUID(), "docker", "Dockerfile", 8080);
        var build = outbox.lastPayload(BuildRequestedEvent.class);
        assertEquals(build.buildJobId(), appService.getDeploymentById(dep).buildJobId());
        return build;
    }

    @Test
    void cancelledBuildIgnoresStaleResultAndDoesNotProvision() {
        var build = startBuild();
        var dep = build.deploymentId();
        appService.cancelDeployment(dep);
        appService.cancelDeployment(dep);
        assertEquals(1, outbox.countByType("BuildCancelRequestedEvent"));
        workflowService.handleBuildCompleted(UUID.randomUUID(), dep, UUID.randomUUID(), build.buildJobId(),
                "repo","repo:tag","simulated:abc");
        assertEquals(DeploymentStatus.CANCEL_REQUESTED, appService.getDeploymentById(dep).status());
        workflowService.handleBuildFailed(UUID.randomUUID(), dep, build.stageExecutionId(), "BUILD_CANCELLED","cancelled");
        assertEquals(DeploymentStatus.CANCELLED, appService.getDeploymentById(dep).status());
        assertEquals(0, outbox.countByType("InfrastructureRequestedEvent"));
    }

    @Test
    void ignoresFailureForAnUnrelatedBuildJob() {
        var build = startBuild();
        workflowService.handleBuildFailed(UUID.randomUUID(), build.deploymentId(), build.stageExecutionId(),
                UUID.randomUUID(), "ERROR", "other job");
        assertEquals(DeploymentStatus.BUILDING, appService.getDeploymentById(build.deploymentId()).status());
    }

    @Test
    void failedBuildCannotLaterSucceed() {
        var build = startBuild();
        var dep = build.deploymentId();
        workflowService.handleBuildFailed(UUID.randomUUID(), dep, build.stageExecutionId(), "DOCKER_BUILD_FAILED","error");
        workflowService.handleBuildCompleted(UUID.randomUUID(), dep, build.stageExecutionId(), build.buildJobId(),
                "repo","repo:tag","simulated:abc");
        assertEquals(DeploymentStatus.FAILED, appService.getDeploymentById(dep).status());
        assertEquals(0, outbox.countByType("InfrastructureRequestedEvent"));
    }

    @Test
    void forwardsVerifiedDigestToRollout() {
        var build = startBuild();
        String digest = "sha256:" + "b".repeat(64);
        workflowService.handleBuildCompleted(UUID.randomUUID(), build.deploymentId(), build.stageExecutionId(),
                build.buildJobId(), "localhost:5000/apps/web","unique",digest);
        var infra = outbox.lastPayload(InfrastructureRequestedEvent.class);
        workflowService.handleInfrastructureReady(UUID.randomUUID(), build.deploymentId(), infra.stageExecutionId(),
                "cluster","target","web.test");
        var deploy = outbox.lastPayload(ApplicationDeployRequestedEvent.class);
        assertEquals("localhost:5000/apps/web@" + digest, deploy.imageUrl());
        assertEquals(digest, deploy.imageDigest());
    }

    private static class MutableClock extends Clock {
        private Instant instant;
        MutableClock(Instant initial) { this.instant = initial; }
        void advance(Duration d) { this.instant = this.instant.plus(d); }
        @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(java.time.ZoneId zone) { return this; }
        @Override public Instant instant() { return instant; }
    }

    private static class InMemoryDeploymentRepo implements DeploymentRepository {
        final Map<UUID, Deployment> store = new ConcurrentHashMap<>();
        @Override public Deployment save(Deployment d) { store.put(d.getId(), d); return d; }
        @Override public Optional<Deployment> findById(UUID id) { return Optional.ofNullable(store.get(id)); }
        @Override public List<Deployment> findByProjectId(UUID projectId) {
            return store.values().stream().filter(d -> d.getProjectId().equals(projectId)).toList();
        }
        @Override public List<Deployment> findByStatusNotIn(Collection<DeploymentStatus> terminal) {
            return store.values().stream().filter(d -> !terminal.contains(d.getStatus())).toList();
        }
    }

    private static class InMemoryInbox implements DeploymentInboxPort {
        final Set<String> keys = ConcurrentHashMap.newKeySet();
        @Override public boolean alreadyProcessed(String c, UUID id) { return keys.contains(c + ":" + id); }
        @Override public void recordProcessed(String c, UUID id, UUID dep, String type, String outcome) {
            keys.add(c + ":" + id);
        }
    }

    private static class InMemoryOutbox implements DeploymentOutboxPort {
        record Entry(UUID id, UUID deploymentId, String type, Object payload, String status) {}
        final List<Entry> entries = Collections.synchronizedList(new ArrayList<>());

        @Override
        public void enqueue(UUID commandId, UUID deploymentId, UUID stageExecutionId,
                            String topic, String partitionKey, String eventType, Object payload) {
            entries.add(new Entry(commandId, deploymentId, eventType, payload, "PENDING"));
        }

        @Override
        public int cancelPendingForDeployment(UUID deploymentId) {
            int c = 0;
            for (int i = 0; i < entries.size(); i++) {
                Entry e = entries.get(i);
                if (e.deploymentId().equals(deploymentId) && "PENDING".equals(e.status())) {
                    entries.set(i, new Entry(e.id(), e.deploymentId(), e.type(), e.payload(), "CANCELLED"));
                    c++;
                }
            }
            return c;
        }

        void markAllDispatched(UUID deploymentId) {
            for (int i = 0; i < entries.size(); i++) {
                Entry e = entries.get(i);
                if (e.deploymentId().equals(deploymentId)) {
                    entries.set(i, new Entry(e.id(), e.deploymentId(), e.type(), e.payload(), "PUBLISHED"));
                }
            }
        }

        @Override
        public boolean hasDispatchedCommand(UUID deploymentId) {
            return entries.stream().anyMatch(e -> e.deploymentId().equals(deploymentId) && "PUBLISHED".equals(e.status()));
        }

        <T> T lastPayload(Class<T> type) {
            for (int i = entries.size() - 1; i >= 0; i--) {
                if (type.isInstance(entries.get(i).payload())) {
                    return type.cast(entries.get(i).payload());
                }
            }
            throw new AssertionError("No payload of type " + type.getSimpleName());
        }

        <T> T findForDeployment(UUID deploymentId, Class<T> type) {
            T found = findForDeploymentOrNull(deploymentId, type);
            if (found == null) throw new AssertionError("Missing " + type.getSimpleName() + " for " + deploymentId);
            return found;
        }

        <T> T findForDeploymentOrNull(UUID deploymentId, Class<T> type) {
            for (int i = entries.size() - 1; i >= 0; i--) {
                Entry e = entries.get(i);
                if (e.deploymentId().equals(deploymentId) && type.isInstance(e.payload())) {
                    return type.cast(e.payload());
                }
            }
            return null;
        }

        long countByType(String eventType) {
            return entries.stream().filter(e -> e.type().equals(eventType)).count();
        }

        String allPayloadsString() {
            return entries.stream().map(e -> String.valueOf(e.payload())).reduce("", (a, b) -> a + b);
        }
    }

    private static class InMemoryIdempotency implements IdempotencyPort {
        final Map<String, IdempotencyRecord> map = new ConcurrentHashMap<>();
        @Override public Optional<IdempotencyRecord> find(String p, UUID proj, String key) {
            return Optional.ofNullable(map.get(p + ":" + proj + ":" + key));
        }
        @Override public void save(String p, UUID proj, String key, String fp, UUID depId) {
            map.put(p + ":" + proj + ":" + key, new IdempotencyRecord(fp, depId));
        }
    }

    private static class InMemoryEnvVars implements EnvironmentVariablesPort {
        final Map<UUID, Map<String, String>> store = new ConcurrentHashMap<>();
        @Override public Map<String, String> storeAndRedact(UUID deploymentId, Map<String, String> raw) {
            if (raw == null || raw.isEmpty()) return Map.of();
            store.put(deploymentId, new LinkedHashMap<>(raw));
            Map<String, String> refs = new LinkedHashMap<>();
            raw.keySet().forEach(k -> refs.put(k, "s2d-secret://" + deploymentId + "/" + k));
            return refs;
        }
        @Override public Map<String, String> resolveSecretReferences(UUID deploymentId) {
            Map<String, String> raw = store.getOrDefault(deploymentId, Map.of());
            Map<String, String> refs = new LinkedHashMap<>();
            raw.keySet().forEach(k -> refs.put(k, "s2d-secret://" + deploymentId + "/" + k));
            return refs;
        }
    }
}
