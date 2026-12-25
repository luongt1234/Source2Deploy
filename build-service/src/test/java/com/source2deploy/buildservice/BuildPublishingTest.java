package com.source2deploy.buildservice;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.buildservice.application.port.output.BuildRunner;
import com.source2deploy.buildservice.application.service.BuildWorker;
import com.source2deploy.buildservice.infrastructure.messaging.consumer.BuildRequestedConsumer;
import com.source2deploy.buildservice.infrastructure.messaging.producer.BuildOutboxRelay;
import com.source2deploy.buildservice.infrastructure.persistence.BuildQueue;
import com.source2deploy.buildservice.infrastructure.runner.SimulatedRunner;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.analysis.BuildPlanDto;
import com.source2deploy.event.build.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;

@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({
    BuildQueue.class,
    org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration.class
})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
class BuildPublishingTest {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", postgres::getJdbcUrl);
        properties.add("spring.datasource.username", postgres::getUsername);
        properties.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired BuildQueue queue;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    final SimulatedRunner runner = new SimulatedRunner();
    final UUID deployment = UUID.randomUUID();
    final UUID stage = UUID.randomUUID();
    final UUID id = UUID.randomUUID();
    final UUID project = UUID.randomUUID();

    @org.junit.jupiter.api.BeforeEach
    void reset() {
        db.execute(
                "TRUNCATE"
                    + " build_jobs,container_images,build_cancellations,build_rejections,build_outbox");
    }

    BuildRequestedEvent request() {
        return new BuildRequestedEvent(
                id,
                deployment,
                stage,
                project,
                UUID.randomUUID(),
                "repo",
                "main",
                "commit",
                "s3://bucket/source",
                "Dockerfile",
                "maven",
                Instant.now());
    }

    void submit(BuildRequestedEvent cmd) {
        queue.accept(id, cmd, runner.mode());
    }

    void work() {
        new BuildWorker(queue, runner, 3).runNext();
    }

    String status() {
        return db.queryForObject("select status from build_jobs", String.class);
    }

    int count(String table) {
        return db.queryForObject("select count(*) from " + table, Integer.class);
    }

    private BuildRequestedEvent groupedRequest() {
        var snapshot = UUID.randomUUID();
        var plan = BuildPlanDto.existingDockerfile(snapshot, "api", ".", "api/Dockerfile", 8080);
        var group = new BuildGroupRef(UUID.randomUUID(), "api", 2, snapshot);
        return new BuildRequestedEvent(id, deployment, stage, project, snapshot, "repo", "main",
                "a".repeat(40), "s3://bucket/source", "api/Dockerfile", "maven", plan, Instant.now(),
                "b".repeat(64), 100L, Instant.now().plusSeconds(300), "user", group);
    }

    @Test
    void legacyListenerNeverSchedulesGroupCommandsOrManifestProposals() {
        var consumer = new BuildRequestedConsumer(queue, runner, json);
        var request = groupedRequest();
        var payload = json.valueToTree(request);
        consumer.handleBuildRequested(
                DomainEvent.of("ManifestProposedEvent", deployment, deployment, payload));
        consumer.handleBuildRequested(
                DomainEvent.of("BuildRequestedEvent", deployment, deployment, payload));
        consumer.handleBuildRequested(DomainEvent.of("BuildCancelRequestedEvent", deployment, deployment,
                new BuildCancelRequestedEvent(id, deployment, stage, request.group())));
        assertEquals(0, count("build_jobs"));
        assertEquals(0, count("build_cancellations"));
        assertEquals(2, db.queryForObject(
                "SELECT count(*) FROM build_rejections WHERE reason='WRONG_BUILD_TOPIC'", Integer.class));
    }

    @Test
    void groupListenerRequiresConsistentEnvelopeAndFencesCancellationByGroup() {
        var cmd = groupedRequest();
        var group = cmd.group();
        var listener = new BuildRequestedConsumer(queue, runner, json);
        listener.handleGroupCommand(DomainEvent.of("BuildRequestedEvent", deployment, deployment, request()));
        listener.handleGroupCommand(DomainEvent.of("BuildRequestedEvent", deployment, UUID.randomUUID(), cmd));
        assertEquals(0, count("build_jobs"));
        assertEquals(2, count("build_rejections"));
        var other = new BuildGroupRef(UUID.randomUUID(), "api", 2, group.sourceSnapshotId());
        listener.handleGroupCommand(DomainEvent.of("BuildCancelRequestedEvent", deployment, other.releaseGroupId(),
                new BuildCancelRequestedEvent(id, deployment, stage, other)));
        var event = DomainEvent.of("BuildRequestedEvent", deployment, group.releaseGroupId(), cmd);
        listener.handleGroupCommand(event);
        listener.handleGroupCommand(event);
        assertEquals(1, count("build_jobs"));
        var claim = queue.claim(runner.mode());
        assertTrue(queue.renew(claim));
        listener.handleGroupCommand(DomainEvent.of("BuildCancelRequestedEvent", deployment, group.releaseGroupId(),
                new BuildCancelRequestedEvent(id, deployment, stage, group)));
        assertFalse(queue.renew(claim));
        queue.finish(claim, null, "BUILD_INTERRUPTED", false);
        assertEquals("CANCELLED", status());
    }

    @Test
    void untrustedGroupCanNeverUseTheSimulatorAsProofOfBuild() {
        submit(groupedRequest());
        work();
        assertEquals("FAILED", status());
        assertEquals(0, count("container_images"));
        assertEquals("GROUP_BUILD_NOT_TRUSTED", db.queryForObject("select error_code from build_jobs", String.class));
    }

    @Test
    void groupedImagesUseCanonicalServiceKeyAndUniqueJobTag() {
        var cmd = groupedRequest();
        assertEquals("test/" + project + "/api", cmd.group().repository("test", project));
        assertEquals("sha-aaaaaaaaaaaa-job-" + id, BuildGroupRef.tag(cmd.commitHash(), id));
        assertNotEquals(BuildGroupRef.tag(cmd.commitHash(), id), BuildGroupRef.tag(cmd.commitHash(), UUID.randomUUID()));
        for (String invalid : java.util.List.of("Api", "a--b", "a/b", "a b")) {
            assertThrows(IllegalArgumentException.class,
                    () -> new BuildGroupRef(UUID.randomUUID(), invalid, 1, cmd.sourceSnapshotId()));
        }
        assertTrue(BuildGroupRef.trusted(project + "@" + cmd.commitHash(), project, cmd.commitHash()));
        assertFalse(BuildGroupRef.trusted(project + "@" + cmd.commitHash(), project, "b".repeat(40)));
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void groupResultsRetainAttemptAndNeverReachLegacyTopics(boolean success) throws Exception {
        var cmd = groupedRequest();
        // Exercise durable storage and outbox independently from Kafka.
        submit(cmd);
        submit(cmd);
        var claim = queue.claim(runner.mode());
        assertEquals(cmd.group(), claim.request().group());
        queue.finish(claim, success ? runner.run(cmd, null) : null, success ? null : "FAILED", false);
        assertEquals(success ? 2 : 1, count("build_outbox"));
        for (var row : db.queryForList("SELECT topic, envelope::text AS body FROM build_outbox")) {
            var envelope = json.readTree((String) row.get("body"));
            var payload = envelope.path("payload");
            assertEquals(cmd.group().releaseGroupId().toString(), envelope.path("correlationId").asText());
            assertEquals(cmd.group(), json.treeToValue(payload.path("group"), BuildGroupRef.class));
            assertEquals(id.toString(), payload.path("buildJobId").asText());
            assertEquals(stage.toString(), payload.path("stageExecutionId").asText());
            assertEquals(deployment.toString(), payload.path("deploymentId").asText());
            if ("ImagePushedEvent".equals(envelope.path("eventType").asText())) {
                assertTrue(success);
                assertEquals(KafkaTopics.GROUP_REGISTRY_EVENTS, row.get("topic"));
            } else {
                assertEquals(success ? "BuildCompletedEvent" : "BuildFailedEvent",
                        envelope.path("eventType").asText());
                assertEquals(KafkaTopics.GROUP_BUILD_EVENTS, row.get("topic"));
            }
        }
    }

    @Test
    void replayAndConflictPreserveResult() {
        var request = request();
        submit(request);
        submit(request);
        assertEquals("QUEUED", status());
        work();
        submit(request);
        submit(request());
        work();
        assertEquals("SUCCESS", status());
        assertEquals(1, count("container_images"));
        assertEquals(1, count("build_rejections"));
        assertEquals(2, count("build_outbox"));
        assertEquals(
                "simulated:" + id,
                db.queryForObject("select image_digest from container_images", String.class));
    }

    @Test
    void rejectsMalformedAndMissingIdentity() {
        var consumer = new BuildRequestedConsumer(queue, runner, json);
        consumer.handleBuildRequested(
                DomainEvent.of("BuildRequestedEvent", deployment, deployment, "bad"));
        consumer.handleBuildRequested(
                DomainEvent.of("BuildRequestedEvent", deployment, deployment, java.util.Map.of()));
        consumer.handleBuildRequested(
                DomainEvent.of("BuildCompletedEvent", deployment, deployment, null));
        assertEquals(2, count("build_rejections"));
        assertEquals(0, count("build_jobs"));
    }

    @Test
    void cancelBeforeArrivalAndDuplicateCancellation() {
        var cancel = new BuildCancelRequestedEvent(id, deployment, stage);
        queue.cancel(cancel);
        queue.cancel(cancel);
        submit(request());
        work();
        assertEquals("CANCELLED", status());
        assertEquals(0, count("container_images"));
        assertEquals(1, count("build_outbox"));
    }

    @Test
    void simultaneousClaimsAndFencing() throws Exception {
        submit(request());
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var start = new CountDownLatch(1);
            Callable<BuildQueue.Claim> task =
                    () -> {
                        start.await();
                        return queue.claim("simulated");
                    };
            var a = pool.submit(task);
            var b = pool.submit(task);
            start.countDown();
            assertNotEquals(a.get() == null, b.get() == null);
            var stale = a.get() == null ? b.get() : a.get();
            db.update("update build_jobs set lease_until=now()-interval '1 second'");
            var gate = new java.util.concurrent.CyclicBarrier(8);
            var candidates = java.util.stream.IntStream.range(0, 8).mapToObj(i -> pool.submit(() -> {
                gate.await(10, java.util.concurrent.TimeUnit.SECONDS);
                return queue.claim("simulated");
            })).toList();
            var winners = new java.util.ArrayList<BuildQueue.Claim>();
            for (var candidate : candidates) {
                var claimed = candidate.get(20, java.util.concurrent.TimeUnit.SECONDS);
                if (claimed != null) winners.add(claimed);
            }
            assertEquals(1, winners.size());
            var current = winners.getFirst();
            assertEquals(2, current.attempt());
            assertFalse(queue.renew(stale));
            queue.finish(stale, null, "STALE", false);
            assertEquals("BUILDING", status());
            queue.cancel(new BuildCancelRequestedEvent(id, deployment, stage));
            assertFalse(queue.renew(current));
            queue.finish(current, runner.run(request(), null), null, false);
            assertEquals("CANCELLED", status());
        }
    }

    @Test
    void retriesTransientErrorsAndEnforcesDeadline() {
        submit(request());
        var claim = queue.claim("simulated");
        queue.finish(claim, null, "TEMPORARY", true);
        assertEquals("QUEUED", status());
        assertEquals(0, count("build_outbox"));
        db.update("update build_jobs set deadline_at=now()-interval '1 second'");
        work();
        assertEquals("FAILED", status());
        assertEquals(
                "BUILD_TIMEOUT",
                db.queryForObject("select error_code from build_jobs", String.class));
    }

    @Test
    void lostWorkerRetainsExactPushIntentForRestart() {
        submit(request());
        var claim = queue.claim("simulated");
        var intent =
                new BuildRunner.Intent(
                        "registry/app", "sha256:" + "a".repeat(64), new byte[] {1, 2, 3}, 12L);
        queue.beforePush(claim, intent);
        db.update("update build_jobs set lease_until=now()-interval '2 seconds'");
        var resumed = queue.claim("simulated");
        assertArrayEquals(intent.manifest(), resumed.intent().manifest());
        assertEquals(intent.digest(), resumed.intent().digest());
        assertThrows(BuildRunner.Failure.class, () -> queue.beforePush(claim, intent));
        assertThrows(
                BuildRunner.Failure.class,
                () ->
                        queue.beforePush(
                                resumed,
                                new BuildRunner.Intent("different", "bad", new byte[0], 0)));
    }

    @Test
    void unexpectedBrokerFailureKeepsBothEventsDurable() {
        submit(request());
        work();
        @SuppressWarnings("unchecked")
        KafkaTemplate<String, Object> offline = mock(KafkaTemplate.class);
        when(offline.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("offline")));
        new BuildOutboxRelay(db, offline, json).publish();
        assertEquals("SUCCESS", status());
        assertEquals(
                2,
                db.queryForObject(
                        "select count(*) from build_outbox where attempts=1 and published_at is"
                            + " null",
                        Integer.class));
    }

    @Test
    void transientRunnerFailureCompletesOnlyAfterRetry() {
        submit(request());
        BuildRunner flaky = mock(BuildRunner.class);
        when(flaky.mode()).thenReturn("simulated");
        when(flaky.run(any(), any()))
                .thenThrow(new BuildRunner.Failure("TEMPORARY", true))
                .thenAnswer(call -> runner.run(call.getArgument(0), call.getArgument(1)));
        var worker = new BuildWorker(queue, flaky, 2);
        worker.runNext();
        assertEquals("QUEUED", status());
        assertEquals(0, count("build_outbox"));
        db.update("update build_jobs set available_at=now()");
        worker.runNext();
        assertEquals("SUCCESS", status());
        assertEquals(2, count("build_outbox"));
        assertEquals(2, queue.details(id).attempt());
    }

    @Test
    void missingStorageFailsOnceEvenOnReplay() {
        var invalid =
                new BuildRequestedEvent(
                        id,
                        deployment,
                        project,
                        "repo",
                        "main",
                        "commit",
                        "Dockerfile",
                        "maven",
                        Instant.now());
        submit(invalid);
        work();
        submit(invalid);
        work();
        assertEquals("FAILED", status());
        assertTrue(
                db.queryForObject("select envelope from build_outbox", String.class)
                        .contains("SNAPSHOT_PATH_MISSING"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void failedAuditDoesNotBlockCompletionAndReplaysSameIdAfterRestart() {
        submit(request());
        work();
        KafkaTemplate<String, Object> kafka = mock(KafkaTemplate.class);
        when(kafka.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.completedFuture(null));
        when(kafka.send(eq("registry.events"), anyString(), any()))
                .thenThrow(new IllegalStateException("offline"))
                .thenReturn(CompletableFuture.completedFuture(null));
        new BuildOutboxRelay(db, kafka, json).publish();
        assertEquals(
                "build.events",
                db.queryForObject(
                        "select topic from build_outbox where published_at is not null",
                        String.class));
        db.update("update build_outbox set available_at=now()");
        new BuildOutboxRelay(db, kafka, json).publish();
        var captor = org.mockito.ArgumentCaptor.forClass(DomainEvent.class);
        verify(kafka, times(2))
                .send(eq("registry.events"), eq(deployment.toString()), captor.capture());
        assertEquals(captor.getAllValues().getFirst(), captor.getAllValues().getLast());
        verify(kafka).send(eq("build.events"), eq(deployment.toString()), any());
    }
}
