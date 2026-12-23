package com.source2deploy.deploymentservice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.deploymentservice.infrastructure.messaging.consumer.ReleaseEventConsumer;
import com.source2deploy.deploymentservice.infrastructure.messaging.producer.DeploymentOutboxPublisher;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.analysis.BuildPlanDto;
import com.source2deploy.event.manifest.*;
import com.source2deploy.event.source.SourceFetchRequestedEvent;
import com.source2deploy.event.source.SourceFetchedEvent;
import com.source2deploy.security.GatewayHop;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Files;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Testcontainers(disabledWithoutDocker = true)
@org.springframework.test.annotation.DirtiesContext
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false",
        "deployment.outbox.poll-interval-ms=3600000", "deployment.timeout.poll-interval-ms=3600000"})
@AutoConfigureMockMvc
class ReleaseGroupIntegrationTest {
    static final String KEY = "c".repeat(64);
    static final String URL = "/api/v1/release-groups";
    static final String REPO = "https://github.com/example/demo.git";
    static final String APPROVE = """
            {"manifestVersion":1,"selectedServices":["app-1","app-2"],"maxParallelBuilds":2,
             "failurePolicy":"ALL_OR_NOTHING","overrides":{"app-1":{"visibility":"PUBLIC"}}}
            """;
    @Container
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) throws Exception {
        var file = Files.createTempFile("release-test-", ".key");
        Files.writeString(file, KEY);
        file.toFile().deleteOnExit();
        registry.add("spring.datasource.url", pg::getJdbcUrl);
        registry.add("spring.datasource.username", pg::getUsername);
        registry.add("spring.datasource.password", pg::getPassword);
        registry.add("security.gateway.key-file", file::toString);
    }

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired ReleaseEventConsumer events;
    @Autowired org.springframework.transaction.support.TransactionTemplate transactions;
    @Autowired com.source2deploy.deploymentservice.infrastructure.persistence.repository.SpringDataDeploymentOutboxRepository outbox;
    @Autowired com.source2deploy.deploymentservice.application.service.ReleaseAnalysisWorkflow workflow;
    @MockBean KafkaTemplate<String, Object> kafka;
    final UUID project = UUID.randomUUID();
    final String owner = UUID.randomUUID().toString();
    final String create = """
            {"projectId":"%s","repositoryUrl":"%s","branch":"main","environment":"dev"}
            """.formatted(project, REPO);

    @BeforeEach
    void setUp() {
        db.update("insert into release_project_grants values (?, 'dev', ?, ?)", project, owner, REPO);
        when(kafka.send(anyString(), anyString(), any())).thenReturn(CompletableFuture.completedFuture(null));
    }

    ResultActions command(String path, String key, String body) throws Exception {
        return mvc.perform(post(URL + path).header(GatewayHop.KEY_HEADER, KEY)
                .header(GatewayHop.SUBJECT_HEADER, owner).header("Idempotency-Key", key)
                .contentType("application/json").content(body));
    }

    JsonNode data(ResultActions action) throws Exception {
        return json.readTree(action.andReturn().getResponse().getContentAsByteArray()).required("data");
    }

    ResultActions read(UUID id, String subject) throws Exception {
        return mvc.perform(get(URL + "/" + id).header(GatewayHop.KEY_HEADER, KEY)
                .header(GatewayHop.SUBJECT_HEADER, subject));
    }

    UUID createGroup() throws Exception {
        var receipt = data(command("", "create", create).andExpect(status().isAccepted()));
        assertEquals("FETCHING_SOURCE", receipt.path("status").asText());
        return UUID.fromString(receipt.required("id").asText());
    }

    <T> T outbox(UUID id, String type, Class<T> target) throws Exception {
        String payload = db.queryForObject("""
                select payload from deployment_outbox_events o join release_groups g on g.coordinator_id=o.deployment_id
                where g.id=? and o.event_type=?
                """, String.class, id, type);
        return json.treeToValue(json.readTree(payload).required("payload"), target);
    }

    DomainEvent<?> source(UUID id, Instant expires) throws Exception {
        var fetch = outbox(id, "SourceFetchRequestedEvent", SourceFetchRequestedEvent.class);
        return DomainEvent.of("SourceFetchedEvent", fetch.deploymentId(), fetch.deploymentId(),
                new SourceFetchedEvent(fetch.commandId(), fetch.deploymentId(), fetch.stageExecutionId(), project,
                        REPO, "main", "a".repeat(40), "S3", "s3://bucket/snapshot", "b".repeat(64), 123L,
                        Instant.now(), expires));
    }

    UUID draft() throws Exception {
        UUID id = createGroup();
        var source = source(id, Instant.now().plusSeconds(3600));
        events.source(source);
        events.source(source);
        var request = outbox(id, "ManifestAnalysisRequestedEvent", ManifestAnalysisRequestedEvent.class);
        var services = IntStream.rangeClosed(1, 10).mapToObj(n -> {
            String key = "app-" + n;
            return new ServiceDefinition(key, ServiceDefinition.Kind.APPLICATION,
                    BuildPlanDto.existingDockerfile(request.source().sourceSnapshotId(), key, ".", key + "/Dockerfile", 8080),
                    List.of("common"), List.of(), n == 1 ? List.of("app-2") : List.of(),
                    ServiceDefinition.Visibility.INTERNAL, null, Map.of());
        }).toList();
        var proposal = new ManifestProposedEvent(request.analysis(),
                new DeploymentManifest(1, 1, request.source(), services), List.of(), Instant.now());
        var reply = DomainEvent.of("ManifestProposedEvent", request.analysis().deploymentId(), id, proposal);
        events.manifest(reply);
        events.manifest(reply);
        var result = data(read(id, owner).andExpect(status().isOk()));
        assertEquals("AWAITING_APPROVAL", result.path("status").asText());
        assertEquals(10, result.at("/proposal/draft/services").size());
        assertEquals(0, countChildren(id));
        assertEquals(2, db.queryForObject("""
                select count(*) from deployment_outbox_events where deployment_id=?
                """, Integer.class, request.analysis().deploymentId()));
        return id;
    }

    int countChildren(UUID group) {
        return db.queryForObject("select count(*) from deployments where release_group_id=? and service_key is not null",
                Integer.class, group);
    }

    @Test
    void approveOnceUnderContentionAndRelayAfterCommit() throws Exception {
        var id = draft();
        var gate = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var calls = List.of("a", "b").stream().map(key -> pool.submit(() -> {
                gate.await();
                return command("/" + id + "/approve", key, APPROVE).andReturn().getResponse().getStatus();
            })).toList();
            int first = calls.getFirst().get();
            int second = calls.getLast().get();
            assertEquals(List.of(202, 409), List.of(Math.min(first, second), Math.max(first, second)));
            command("/" + id + "/approve", first == 202 ? "a" : "b", APPROVE).andExpect(status().isAccepted());
        }
        assertEquals(2, countChildren(id));
        assertEquals(1, db.queryForObject("""
                select count(distinct source_snapshot_id) from deployments where release_group_id=?
                and commit_hash=? and source_storage_path='s3://bucket/snapshot' and archive_checksum=? and archive_size=123
                """, Integer.class, id, "a".repeat(40), "b".repeat(64)));
        assertEquals(2, db.queryForObject("""
                select count(*) from deployments where release_group_id=? and service_key is not null
                and build_plan_json is not null and build_job_id is null and status='PENDING'
                """, Integer.class, id));
        var result = data(read(id, owner));
        assertEquals("PUBLIC", result.at("/approval/manifest/services/0/visibility").asText());
        assertEquals(2, result.path("children").size());
        assertEquals(10, result.at("/proposal/draft/services").size());
        assertEquals("INTERNAL", result.at("/proposal/draft/services/0/visibility").asText());
        var event = outbox(id, "ReleaseApprovedEvent", JsonNode.class);
        assertEquals(id.toString(), event.path("releaseGroupId").asText());
        var correlation = db.queryForObject("""
                select payload::jsonb->>'correlationId' from deployment_outbox_events
                where partition_key=? and event_type='ReleaseApprovedEvent'
                """, String.class, id.toString());
        assertEquals(id.toString(), correlation);
        var publisher = new DeploymentOutboxPublisher(outbox, kafka, json, transactions, 100, 30, 5);
        assertTrue(publisher.claimAndPublishBatch() > 0);
        assertEquals(0, publisher.claimAndPublishBatch());
    }

    @Test
    void permissionsAndIdempotencyAreEnforcedBeforeFetching() throws Exception {
        command("", "bad", create.replace("dev", "prod")).andExpect(status().isForbidden());
        command("", "bad", create.replace("demo", "other")).andExpect(status().isForbidden());
        mvc.perform(post(URL).header("X-User-Id", owner).contentType("application/json").content(create))
                .andExpect(status().isForbidden());
        UUID id = createGroup();
        assertEquals(id, createGroup());
        command("", "create", create.replace("main", "next")).andExpect(status().isConflict());
        read(id, "another").andExpect(status().isForbidden());
        var coordinator = db.queryForObject("select coordinator_id from release_groups where id=?", UUID.class, id);
        mvc.perform(get("/api/v1/deployments/" + coordinator).header(GatewayHop.KEY_HEADER, KEY))
                .andExpect(status().isNotFound());
        db.update("delete from release_project_grants where project_id=?", project);
        read(id, owner).andExpect(status().isForbidden());
    }

    @Test
    void rejectsStaleVersionMissingDependenciesInvalidOverridesAndExpiredSource() throws Exception {
        var id = draft();
        String path = "/" + id + "/approve";
        command(path, "old", APPROVE.replace("Version\":1", "Version\":2")).andExpect(status().isConflict());
        command(path, "dep", APPROVE.replace(",\"app-2\"", "")).andExpect(status().isBadRequest());
        command(path, "escape", APPROVE.replace("\"visibility\":\"PUBLIC\"", "\"dockerfilePath\":\"../Dockerfile\""))
                .andExpect(status().isBadRequest());
        db.update("update release_groups set snapshot_expires_at=now()-interval '1 hour' where id=?", id);
        command(path, "late", APPROVE).andExpect(status().isConflict());
        assertEquals(0, countChildren(id));
    }

    @Test
    void staleSourceCannotAdvanceAndTimeoutStopsLateResults() throws Exception {
        var id = createGroup();
        var ready = source(id, Instant.now().plusSeconds(60));
        var stale = (SourceFetchedEvent) ready.payload();
        events.source(DomainEvent.of("SourceFetchedEvent", stale.deploymentId(), stale.deploymentId(),
                new SourceFetchedEvent(stale.sourceSnapshotId(), stale.deploymentId(), UUID.randomUUID(),
                        project, REPO, "main", stale.commitHash(), stale.storagePath(), Instant.now())));
        read(id, owner).andExpect(jsonPath("$.data.status").value("FETCHING_SOURCE"));
        db.update("update release_groups set deadline_at=now()-interval '1 minute' where id=?", id);
        workflow.expire();
        events.source(ready);
        read(id, owner).andExpect(jsonPath("$.data.errorCode").value("STAGE_TIMEOUT"));
    }

    @Test
    void mismatchedAnalysisIsIgnoredAndTerminalFailureIsIdempotent() throws Exception {
        var id = createGroup();
        events.source(source(id, Instant.now().plusSeconds(120)));
        var request = outbox(id, "ManifestAnalysisRequestedEvent", ManifestAnalysisRequestedEvent.class);
        var ref = request.analysis();
        var other = new ManifestAnalysisRef(UUID.randomUUID(), id, ref.deploymentId(), ref.stageExecutionId());
        events.manifest(DomainEvent.of("ManifestAnalysisFailedEvent", ref.deploymentId(), id,
                new ManifestAnalysisFailedEvent(other, request.source(), "INVALID_MANIFEST", Instant.now())));
        read(id, owner).andExpect(jsonPath("$.data.status").value("ANALYZING"));
        var failure = DomainEvent.of("ManifestAnalysisFailedEvent", ref.deploymentId(), id,
                new ManifestAnalysisFailedEvent(ref, request.source(), "INVALID_MANIFEST", Instant.now()));
        events.manifest(failure);
        events.manifest(failure);
        read(id, owner).andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.errorCode").value("INVALID_MANIFEST"));
        assertEquals(0, countChildren(id));
    }

    @Test
    void cancellationWinsOverLateSourceAndApproval() throws Exception {
        UUID id = createGroup();
        var source = source(id, Instant.now().plusSeconds(60));
        command("/" + id + "/cancel", "stop", "").andExpect(status().isAccepted());
        events.source(source);
        read(id, owner).andExpect(jsonPath("$.data.status").value("CANCELLED"));
        command("/" + id + "/approve", "late", APPROVE).andExpect(status().isConflict());
        assertEquals(0, countChildren(id));
    }

    @Test
    void retryOnlyFailedApprovedChildAndCancelRunningAttempt() throws Exception {
        var id = draft();
        command("/" + id + "/approve", "approve", APPROVE).andExpect(status().isAccepted());
        String retry = "/" + id + "/services/app-2/retry";
        command(retry, "early", "").andExpect(status().isConflict());
        db.update("update deployments set status='FAILED' where release_group_id=? and service_key='app-2'", id);
        db.update("update release_groups set status='FAILED' where id=?", id);
        command(retry, "retry", "").andExpect(status().isAccepted());
        command(retry, "retry", "").andExpect(status().isAccepted());
        command(retry, "twice", "").andExpect(status().isConflict());
        assertEquals(2, countChildren(id));
        var job = UUID.randomUUID();
        db.update("""
                update deployments set status='BUILDING',build_job_id=? where release_group_id=? and service_key='app-1'
                """, job, id);
        db.update("""
                insert into release_build_attempts(job_id,deployment_id,stage_execution_id,attempt,status)
                select ?,id,gen_random_uuid(),1,'BUILDING' from deployments where build_job_id=?
                """, job, job);
        command("/" + id + "/cancel", "cancel", "").andExpect(status().isAccepted());
        assertEquals(1, db.queryForObject("""
                select count(*) from deployment_outbox_events where event_type='BuildCancelRequestedEvent'
                and topic='group.build.events' and payload like ?
                """, Integer.class, "%" + job + "%"));
        command(retry, "stopped", "").andExpect(status().isConflict());
    }
}
