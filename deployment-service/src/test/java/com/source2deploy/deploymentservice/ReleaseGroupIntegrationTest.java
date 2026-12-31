package com.source2deploy.deploymentservice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.deploymentservice.infrastructure.messaging.consumer.ReleaseEventConsumer;
import com.source2deploy.deploymentservice.infrastructure.messaging.producer.DeploymentOutboxPublisher;
import com.source2deploy.event.build.*;
import com.source2deploy.deploymentservice.application.service.ReleaseGroupService;
import com.source2deploy.deploymentservice.domain.exception.ReleaseException;
import com.source2deploy.deploymentservice.domain.model.ReleasePolicy;
import com.source2deploy.deploymentservice.application.port.output.DeploymentOutboxPort;
import com.source2deploy.deploymentservice.application.service.ReleaseBuildScheduler;
import com.source2deploy.deploymentservice.infrastructure.persistence.ReleaseBuildStore;
import com.source2deploy.deploymentservice.infrastructure.persistence.ReleaseStore;
import com.source2deploy.deploymentservice.infrastructure.messaging.consumer.GroupBuildResultConsumer;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.analysis.BuildPlanDto;
import com.source2deploy.event.manifest.*;
import com.source2deploy.event.runtime.GroupRuntimeAlert;
import com.source2deploy.event.runtime.GroupRuntimeSample;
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
        "RELEASE_ROLLOUT_ENABLED=true", "release.build.poll-ms=3600000", "BUILD_REGISTRY=http://localhost:5000", "RELEASE_BUILD_TRUSTED_SOURCE=",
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
    @Autowired com.source2deploy.deploymentservice.infrastructure.messaging.consumer.ProjectGrantSyncConsumer grantSync;
    @Autowired com.source2deploy.deploymentservice.infrastructure.persistence.JpaEnvironmentVariablesAdapter envVars;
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
        return draft("create", Map.of());
    }

    UUID draft(String keyName, Map<String,String> hashes) throws Exception {
        var created = data(command("", keyName, create).andExpect(status().isAccepted()));
        UUID id = UUID.fromString(created.required("id").asText());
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
                new DeploymentManifest(1, 1, request.source(), services), List.of(), Instant.now(), hashes);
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

    @MockBean com.source2deploy.deploymentservice.infrastructure.registry.BuildImageLookup lookup;
    @Autowired com.source2deploy.deploymentservice.application.service.BuildReusePlanner reusePlanner;

    private static final String HASH = "v1:" + "a".repeat(64);
    private static final Map<String,String> INPUTS = Map.of("app-1", HASH, "app-2", HASH);

    private UUID baseline() throws Exception {
        var original = draft("original",INPUTS);
        command("/"+original+"/approve","initial",APPROVE).andExpect(status().isAccepted());
        assertEquals(2,scheduler(2).dispatch());
        jobs(original).forEach(job -> results.receive(success(job,DIGEST)));
        when(lookup.trusted(any())).thenReturn(true);
        when(lookup.available(any(),any())).thenReturn(true);
        return original;
    }

    private String reuse(UUID previous) {
        return APPROVE.replace("\"manifestVersion\"", "\"reuseFromGroupId\":\""+previous+"\",\"manifestVersion\"");
    }

    @Test void skipsOnlyUnchangedBuildsAndRetainsOriginalJobAcrossReleases() throws Exception {
        var original = baseline();
        var nextInputs = Map.of("app-1",HASH,"app-2","v1:"+"b".repeat(64));
        var next = draft("next",nextInputs);
        var path = "/"+next+"/approve";
        command(path,"approve",reuse(original)).andExpect(status().isAccepted());
        command(path,"approve",reuse(original)).andExpect(status().isAccepted());
        command(path,"approve",APPROVE).andExpect(status().isConflict());
        assertEquals(1,scheduler(2).dispatch());
        assertEquals(List.of("app-2"),jobs(next).stream().map(j -> j.group().serviceKey()).toList());
        results.receive(success(jobs(next).getFirst(),DIGEST));
        var firstJob = jobs(original).getFirst().buildJobId().toString();
        read(next,owner).andExpect(jsonPath("$.data.status").value("BUILD_SUCCEEDED"))
                .andExpect(jsonPath("$.data.reuse.reusedJobs.app-1").value(firstJob))
                .andExpect(jsonPath("$.data.children[0].attempt").value(0))
                .andExpect(jsonPath("$.data.children[0].imageDigest").value(DIGEST));
        var same = draft("same",nextInputs);
        command("/"+same+"/approve","unchanged",reuse(next)).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.status").value("BUILD_SUCCEEDED"));
        read(same,owner).andExpect(jsonPath("$.data.reuse.reusedJobs.app-1").value(firstJob))
                .andExpect(jsonPath("$.data.statusCounts.BUILD_SUCCEEDED").value(2));
        assertEquals(0,scheduler(2).dispatch());
        assertTrue(jobs(same).isEmpty());
        assertEquals(0,infrastructure(same));
    }

    @Test void missingProofRegistryMismatchOrRolloutAlwaysRebuildsWholeSelection() throws Exception {
        var original = baseline();
        for (String cause : List.of("INPUTS_UNKNOWN","REGISTRY_UNVERIFIED","ROLLOUT","BASELINE_UNAVAILABLE","UNTRUSTED")) {
            when(lookup.available(any(),any())).thenReturn(!cause.equals("REGISTRY_UNVERIFIED"));
            when(lookup.trusted(any())).thenReturn(!cause.equals("UNTRUSTED"));
            var next = draft("draft-"+cause,cause.equals("INPUTS_UNKNOWN") ? Map.of("app-1",HASH) : INPUTS);
            String body = reuse(cause.equals("BASELINE_UNAVAILABLE") ? UUID.randomUUID() : original);
            if (cause.equals("ROLLOUT")) body = body.replace("\"manifestVersion\"","\"rollout\":true,\"manifestVersion\"");
            command("/"+next+"/approve",cause,body).andExpect(status().isAccepted());
            read(next,owner).andExpect(jsonPath("$.data.reuse.reason").value(cause))
                    .andExpect(jsonPath("$.data.statusCounts.PENDING").value(2));
            assertEquals(2,scheduler(2).dispatch());
            jobs(next).forEach(job -> results.receive(success(job,DIGEST)));
            assertEquals(cause.equals("ROLLOUT") ? 1 : 0,infrastructure(next));
        }
    }

    @Test void changesPropagateAlongImageEdgesAndNotRuntimeEdges() throws Exception {
        var hashes = Map.of("app-1",HASH,"app-2",HASH,"app-3",HASH);
        var original = draft("before",hashes);
        var chain = IMAGE_DEPENDENCY.replace("\"overrides\":{",
                "\"overrides\":{\"app-3\":{\"imageInputs\":{\"S2D_IMAGE_API\":\"app-2\"}},");
        command("/"+original+"/approve","base",chain).andExpect(status().isAccepted());
        for (int i=0;i<3;i++) {
            assertEquals(1,scheduler(3).dispatch());
            results.receive(success(jobs(original).get(i),DIGEST));
        }
        when(lookup.trusted(any())).thenReturn(true);
        when(lookup.available(any(),any())).thenReturn(true);
        var changed = new java.util.HashMap<>(hashes);
        changed.put("app-1","v1:"+"d".repeat(64));
        var next = draft("after",changed);
        var approval = chain.replace("\"manifestVersion\"","\"reuseFromGroupId\":\""+original+"\",\"manifestVersion\"");
        command("/"+next+"/approve","changed",approval).andExpect(status().isAccepted());
        read(next,owner).andExpect(jsonPath("$.data.reuse.reason").value("COMPARED"))
                .andExpect(jsonPath("$.data.statusCounts.PENDING").value(3));
        command("/"+next+"/cancel","cancel-next","").andExpect(status().isAccepted());

        var override = draft("override",hashes);
        command("/"+override+"/approve","override-arg",approval.replace("S2D_IMAGE_BASE","S2D_IMAGE_OTHER"))
                .andExpect(status().isAccepted());
        read(override,owner).andExpect(jsonPath("$.data.statusCounts.PENDING").value(2))
                .andExpect(jsonPath("$.data.reuse.reusedJobs.app-1").value(jobs(original).getFirst().buildJobId().toString()));
        assertEquals(1,scheduler(3).dispatch());
        assertTrue(jobs(override).getFirst().imageInputs().get("S2D_IMAGE_OTHER").endsWith("@"+DIGEST));
        results.receive(success(jobs(override).getFirst(),DIGEST));
        assertEquals(1,scheduler(3).dispatch());
        results.receive(success(jobs(override).getLast(),DIGEST));
        read(override,owner).andExpect(jsonPath("$.data.status").value("BUILD_SUCCEEDED"));
    }

    @Test void inconsistentDigestOfPreviousJobFallsBackBeforeCheckingRegistry() throws Exception {
        var original = baseline();
        db.update("update release_build_attempts set image_digest=? where job_id=?",
                "sha256:"+"e".repeat(64),jobs(original).getFirst().buildJobId());
        var next = draft("new-attempt",INPUTS);
        command("/"+next+"/approve","bad-origin",reuse(original)).andExpect(status().isAccepted());
        read(next,owner).andExpect(jsonPath("$.data.reuse.reason").value("INPUTS_UNKNOWN"))
                .andExpect(jsonPath("$.data.statusCounts.PENDING").value(2));
        org.mockito.Mockito.verify(lookup,org.mockito.Mockito.never()).available(any(),any());
    }

    @Test void wrongOwnerCannotSupplyABaseline() throws Exception {
        var original = baseline();
        db.update("update deployments set created_by='someone-else' where release_group_id=?",original);
        var next = draft("new-owner",INPUTS);
        command("/"+next+"/approve","different-owner",reuse(original)).andExpect(status().isAccepted());
        read(next,owner).andExpect(jsonPath("$.data.reuse.reason").value("BASELINE_UNAVAILABLE"))
                .andExpect(jsonPath("$.data.statusCounts.PENDING").value(2));
        org.mockito.Mockito.verify(lookup,org.mockito.Mockito.never()).available(any(),any());
    }

    int countChildren(UUID group) {
        return db.queryForObject("select count(*) from deployments where release_group_id=? and service_key is not null",
                Integer.class, group);
    }

    @Test
    void approveOnceUnderContentionAndRelayAfterCommit() throws Exception {
        // This container is shared between test methods. Isolate the batch produced below.
        var previous = new DeploymentOutboxPublisher(outbox, kafka, json, transactions, 100, 30, 5);
        while (previous.claimAndPublishBatch() == 100) { /* drain older groups */ }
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
                insert into release_build_attempts(job_id,deployment_id,stage_execution_id,attempt,status,
                                                   manifest_version,deadline_at)
                select ?,id,gen_random_uuid(),1,'BUILDING',manifest_version,now()+interval '15 minutes'
                from deployments where build_job_id=?
                """, job, job);
        command("/" + id + "/cancel", "cancel", "").andExpect(status().isAccepted());
        assertEquals(1, db.queryForObject("""
                select count(*) from deployment_outbox_events where event_type='BuildCancelRequestedEvent'
                and topic='group.build.events' and payload like ?
                """, Integer.class, "%" + job + "%"));
        command(retry, "stopped", "").andExpect(status().isConflict());
        db.update("update release_build_attempts set status='CANCELLED' where job_id=?", job);
    }

    @Autowired ReleaseStore releases;
    @Autowired com.source2deploy.deploymentservice.infrastructure.persistence.ReleaseRuntimeStore runtimeStore;
    @Autowired com.source2deploy.deploymentservice.infrastructure.messaging.consumer.RuntimeConsumer runtimeEvents;
    @Autowired ReleaseBuildStore builds;
    @Autowired DeploymentOutboxPort commands;
    @Autowired GroupBuildResultConsumer results;
    @Autowired com.source2deploy.deploymentservice.infrastructure.messaging.consumer.GroupRolloutConsumer rollout;

    ReleaseBuildScheduler scheduler(int capacity, String pin) {
        return new ReleaseBuildScheduler(releases, builds, commands, transactions,
                java.time.Clock.systemUTC(), pin, capacity, 15);
    }

    ReleaseBuildScheduler scheduler(int capacity) {
        return scheduler(capacity, project + "@" + "a".repeat(40));
    }

    List<BuildRequestedEvent> jobs(UUID id) {
        return db.queryForList("""
                select o.payload from deployment_outbox_events o join deployments d on d.id=o.deployment_id
                where d.release_group_id=? and o.event_type='BuildRequestedEvent' order by d.service_key
                """, String.class, id).stream().map(payload -> {
            try {
                var envelope = json.readTree(payload);
                assertEquals(id.toString(), envelope.required("correlationId").asText());
                return json.treeToValue(envelope.required("payload"), BuildRequestedEvent.class);
            } catch (Exception ex) {
                throw new AssertionError(ex);
            }
        }).toList();
    }

    DomainEvent<?> success(BuildRequestedEvent job, String digest) {
        var group = job.group();
        return DomainEvent.of("BuildCompletedEvent", job.deploymentId(), group.releaseGroupId(),
                new BuildCompletedEvent(job.buildJobId(), job.deploymentId(), job.stageExecutionId(), job.projectId(),
                        "localhost:5000/" + group.repository("source2deploy", job.projectId()),
                        BuildGroupRef.tag(job.commitHash(), job.buildJobId()), digest, 30, Instant.now(), group));
    }

    static final String DIGEST = "sha256:" + "c".repeat(64);

    @Test
    void racingSchedulersRespectDispatchedJobsAndOnlyMainResultReleasesSlot() throws Exception {
        var group = draft();
        assertEquals(0, scheduler(3).dispatch());
        command("/" + group + "/approve", "approve", APPROVE.replace("\"app-2\"", "\"app-2\",\"app-3\""))
                .andExpect(status().isAccepted());
        assertEquals(0, scheduler(3, "").dispatch());
        assertEquals(0, scheduler(3, project + "@" + "f".repeat(40)).dispatch());
        var gate = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var calls = IntStream.range(0, 2).mapToObj(i -> pool.submit(() -> {
                gate.await();
                return scheduler(3).dispatch();
            })).toList();
            assertEquals(2, calls.getFirst().get() + calls.getLast().get());
        }
        var batch = jobs(group);
        assertEquals(2, batch.size());
        assertEquals(batch.getFirst().sourceSnapshotId(), batch.getLast().sourceSnapshotId());
        assertNotEquals(batch.getFirst().buildJobId(), batch.getLast().buildJobId());
        assertTrue(batch.stream().allMatch(j -> j.deadlineAt().isAfter(j.requestedAt()) &&
                j.buildPlan().buildContext().equals(".") && j.group().manifestVersion() == 1 &&
                j.requestedBy().equals(owner) && j.archiveChecksum().equals("b".repeat(64))));
        var first = batch.getFirst();
        var completed = success(first, DIGEST);
        results.receive(DomainEvent.of("ImagePushedEvent", first.deploymentId(), group, completed.payload()));
        results.receive(DomainEvent.of("BuildCompletedEvent", first.deploymentId(), UUID.randomUUID(), completed.payload()));
        assertEquals(0, scheduler(3).dispatch());
        results.receive(completed);
        results.receive(completed);
        read(group, owner).andExpect(jsonPath("$.data.status").value("BUILDING"));
        assertEquals(1, scheduler(3).dispatch());
        assertEquals(0, scheduler(3).dispatch());
        var all = jobs(group);
        assertEquals(3, all.size());
        results.receive(success(all.get(1), DIGEST));
        results.receive(success(all.get(2), DIGEST));
        read(group, owner).andExpect(jsonPath("$.data.status").value("BUILD_SUCCEEDED"));
        assertEquals(3, db.queryForObject("""
                select count(*) from release_build_attempts a join deployments d on a.deployment_id=d.id
                where d.release_group_id=? and a.image_digest=? and a.manifest_version=1 and d.status='BUILD_SUCCEEDED'
                """, Integer.class, group, DIGEST));
        assertEquals(0, db.queryForObject("""
                select count(*) from deployment_outbox_events o join deployments d on d.id=o.deployment_id
                where d.release_group_id=? and o.topic='infrastructure.events'
                """, Integer.class, group));
    }

    @Test
    void globalCapTimeoutAndStaleResultCannotResurrectJob() throws Exception {
        var id = draft();
        command("/" + id + "/approve", "approve", APPROVE).andExpect(status().isAccepted());
        assertEquals(1, scheduler(1).dispatch());
        var first = jobs(id).getFirst();
        assertEquals(0, scheduler(1).dispatch());
        db.update("update release_build_attempts set deadline_at=now()-interval '1 minute' where job_id=?",
                first.buildJobId());
        assertEquals(1, scheduler(1).dispatch());
        results.receive(success(first, DIGEST));
        results.receive(success(jobs(id).getLast(), "invalid"));
        read(id, owner).andExpect(jsonPath("$.data.status").value("BUILD_FAILED"))
                .andExpect(jsonPath("$.data.children[0].errorCode").value("BUILD_TIMEOUT"))
                .andExpect(jsonPath("$.data.children[1].errorCode").value("INVALID_IMAGE_RESULT"));
        assertEquals(0, scheduler(1).dispatch());
    }

    @Test
    void retryPreservesSiblingDigestAndFencesThePreviousAttempt() throws Exception {
        var id = draft();
        command("/" + id + "/approve", "approve", APPROVE).andExpect(status().isAccepted());
        assertEquals(2, scheduler(2).dispatch());
        var batch = jobs(id);
        var failed = batch.getFirst();
        results.receive(success(batch.getLast(), DIGEST));
        results.receive(DomainEvent.of("BuildFailedEvent", failed.deploymentId(), id,
                new BuildFailedEvent(failed.buildJobId(), failed.deploymentId(), failed.stageExecutionId(), project,
                        "DOCKER_BUILD_FAILED", null, null, Instant.now(), failed.group())));
        command("/" + id + "/services/app-1/retry", "retry", "").andExpect(status().isAccepted());
        assertEquals(1, scheduler(2).dispatch());
        var retry = jobs(id).stream().filter(j -> j.deploymentId().equals(failed.deploymentId())
                && !j.buildJobId().equals(failed.buildJobId())).findFirst().orElseThrow();
        assertNotEquals(failed.stageExecutionId(), retry.stageExecutionId());
        assertEquals(failed.group(), retry.group());
        results.receive(success(failed, DIGEST));
        read(id, owner).andExpect(jsonPath("$.data.children[0].status").value("BUILDING"))
                .andExpect(jsonPath("$.data.children[1].imageDigest").value(DIGEST));
        results.receive(success(retry, "sha256:" + "d".repeat(64)));
        read(id, owner).andExpect(jsonPath("$.data.status").value("BUILD_SUCCEEDED"));
        assertEquals(List.of("FAILED", "BUILD_SUCCEEDED"), db.queryForList("""
                select status from release_build_attempts where deployment_id=? order by attempt
                """, String.class, failed.deploymentId()));
    }

    @Test
    void expiredSnapshotAfterApprovalStopsBeforeDispatch() throws Exception {
        var id = draft();
        command("/" + id + "/approve", "approve", APPROVE).andExpect(status().isAccepted());
        db.update("update release_groups set snapshot_expires_at=now()-interval '1 minute' where id=?", id);
        assertEquals(0, scheduler(2).dispatch());
        assertTrue(jobs(id).isEmpty());
        read(id, owner).andExpect(jsonPath("$.data.status").value("BUILD_FAILED"))
                .andExpect(jsonPath("$.data.children[0].errorCode").value("SNAPSHOT_EXPIRED"));
    }

    @Test
    void cancellationStopsSchedulingAndWaitsForActiveWorker() throws Exception {
        var id = draft();
        command("/" + id + "/approve", "approve", APPROVE).andExpect(status().isAccepted());
        assertEquals(1, scheduler(1).dispatch());
        var running = jobs(id).getFirst();
        command("/" + id + "/cancel", "cancel", "").andExpect(status().isAccepted());
        read(id, owner).andExpect(jsonPath("$.data.status").value("CANCEL_REQUESTED"));
        assertEquals(0, scheduler(2).dispatch());
        results.receive(DomainEvent.of("BuildFailedEvent", running.deploymentId(), id,
                new BuildFailedEvent(running.buildJobId(), running.deploymentId(), running.stageExecutionId(), project,
                        "BUILD_CANCELLED", null, null, Instant.now(), running.group())));
        read(id, owner).andExpect(jsonPath("$.data.status").value("CANCELLED"));
        assertEquals(1, jobs(id).size());
    }

    private static final String IMAGE_DEPENDENCY = """
            {"manifestVersion":1,"selectedServices":["app-1","app-2","app-3"],
             "failurePolicy":"ALL_OR_NOTHING","maxParallelBuilds":2,
             "overrides":{"app-2":{"imageInputs":{"S2D_IMAGE_BASE":"app-1"}}}}
            """;

    int infrastructure(UUID id) {
        return db.queryForObject("""
                select count(*) from deployment_outbox_events where partition_key=?
                  and topic='group.infrastructure.events' and event_type='GroupInfrastructureRequestedEvent'
                """, Integer.class, id.toString());
    }

    @Test
    void failureBlocksOnlyDependentsAndManualRetrySuppliesVerifiedImage() throws Exception {
        var id = draft();
        var path = "/" + id + "/approve";
        command(path, "bad", IMAGE_DEPENDENCY.replace("S2D_IMAGE_BASE", "SECRET"))
                .andExpect(status().isBadRequest());
        command(path, "missing", IMAGE_DEPENDENCY.replace(":\"app-1\"", ":\"app-10\""))
                .andExpect(status().isBadRequest());
        command(path, "approve", IMAGE_DEPENDENCY).andExpect(status().isAccepted());
        assertEquals(2, scheduler(3).dispatch());
        var batch = jobs(id);
        assertEquals(List.of("app-1", "app-3"), batch.stream().map(j -> j.group().serviceKey()).toList());
        var a = batch.getFirst();
        var failure = DomainEvent.of("BuildFailedEvent", a.deploymentId(), id,
                new BuildFailedEvent(a.buildJobId(), a.deploymentId(), a.stageExecutionId(), project,
                        "DOCKER_BUILD_FAILED", "password=never-export", "TOKEN=never-export", Instant.now(), a.group()));
        results.receive(failure);
        results.receive(failure);
        read(id, owner).andExpect(jsonPath("$.data.status").value("BUILDING"))
                .andExpect(jsonPath("$.data.statusCounts.BLOCKED").value(1))
                .andExpect(jsonPath("$.data.children[1].blockedBy[0]").value("app-1"));
        results.receive(success(batch.getLast(), DIGEST));
        read(id, owner).andExpect(jsonPath("$.data.status").value("BUILD_FAILED"))
                .andExpect(jsonPath("$.data.blockingServices[0]").value("app-1"));
        assertEquals(0, scheduler(3).dispatch());
        assertEquals(0, infrastructure(id));
        assertEquals(0, db.queryForObject("""
                select count(*) from deployment_outbox_events where payload like '%never-export%'
                """, Integer.class));

        command("/" + id + "/services/app-1/retry", "again", "").andExpect(status().isAccepted());
        assertEquals(1, scheduler(3).dispatch());
        var retry = jobs(id).stream().filter(j -> j.deploymentId().equals(a.deploymentId())
                && !j.buildJobId().equals(a.buildJobId())).findFirst().orElseThrow();
        results.receive(success(a, DIGEST));
        assertEquals(0, scheduler(3).dispatch());
        results.receive(success(retry, DIGEST));
        assertEquals(1, scheduler(3).dispatch());
        var b = jobs(id).stream().filter(j -> j.group().serviceKey().equals("app-2")).findFirst().orElseThrow();
        assertEquals(Map.of("S2D_IMAGE_BASE", "localhost:5000/source2deploy/" + project + "/app-1@" + DIGEST),
                b.imageInputs());
        results.receive(success(b, DIGEST));
        read(id, owner).andExpect(jsonPath("$.data.status").value("BUILD_SUCCEEDED"))
                .andExpect(jsonPath("$.data.statusCounts.BUILD_SUCCEEDED").value(3))
                .andExpect(jsonPath("$.data.children[0].attempt").value(2))
                .andExpect(jsonPath("$.data.children[2].attempt").value(1));
        assertEquals(0, infrastructure(id));
    }

    @Test
    void controlOutboxAndHistoryRetainSuccessfulBuildAndFenceRetry() throws Exception {
        var id = draft();
        String path = "/"+id;
        String request = APPROVE.replace("\"manifestVersion\"", "\"rollout\":true,\"manifestVersion\"");
        command(path+"/approve","approve",request).andExpect(status().isAccepted());
        assertEquals(2,scheduler(2).dispatch());
        for (var job : jobs(id)) results.receive(success(job,DIGEST));
        var cmd = outbox(id,"GroupInfrastructureRequestedEvent",GroupInfrastructureRequestedEvent.class);
        var services = new java.util.TreeMap<String,GroupRolloutEvent.Service>();
        cmd.images().forEach((key,image) -> services.put(key,new GroupRolloutEvent.Service(image,
                GroupRolloutEvent.Status.STARTING,GroupRolloutEvent.Health.CHECKING,null)));
        var start = new GroupRolloutEvent(cmd.commandId(),id,project,cmd.environment(),1,2,
                GroupRolloutEvent.Phase.STARTING,List.of("app-2"),null,services,null);
        // A decision produced before the previous-release field existed must still be controllable.
        var legacy = json.valueToTree(start);
        ((com.fasterxml.jackson.databind.node.ObjectNode)legacy).remove("previous");
        rollout.receive(DomainEvent.of("GroupRolloutEvent",id,id,legacy));
        mvc.perform(post(URL+path+"/cancel").header(GatewayHop.KEY_HEADER,KEY)
                .header(GatewayHop.SUBJECT_HEADER,"other").header("Idempotency-Key","bad"))
                .andExpect(status().isForbidden());
        var receipt = data(command(path+"/cancel","cancel","").andExpect(status().isAccepted()));
        assertEquals("BUILD_SUCCEEDED",receipt.path("status").asText());
        assertEquals(receipt,data(command(path+"/cancel","cancel","").andExpect(status().isAccepted())));
        assertEquals(receipt,data(command(path+"/cancel","again","").andExpect(status().isAccepted())));
        var envelope = json.readTree(db.queryForObject("""
                select payload from deployment_outbox_events where id=?
                """,String.class,UUID.fromString(receipt.path("controlRequestId").asText())));
        assertEquals(id.toString(),envelope.path("aggregateId").asText());
        assertEquals(id.toString(),envelope.path("correlationId").asText());
        var control = outbox(id,"GroupRolloutControl",GroupRolloutControl.class);
        assertEquals(control.requestId().toString(),envelope.path("eventId").asText());
        assertEquals(GroupRolloutControl.Operation.CANCEL,control.operation());
        String retry = path+"/rollout/retry-rollback?revision=";
        command(path+"/rollout/retry-rollback","missing-revision","").andExpect(status().isBadRequest());
        command(retry+"0","zero","").andExpect(status().isBadRequest());
        command(retry+"2","early","").andExpect(status().isConflict());
        var result = new GroupRolloutControl.Result(control,GroupRolloutControl.Outcome.APPLIED,3);
        rollout.controlResult(DomainEvent.of("GroupRolloutControlResult",id,UUID.randomUUID(),result));
        read(id,owner).andExpect(jsonPath("$.data.rolloutControls[0].outcome").value("QUEUED"));
        rollout.controlResult(DomainEvent.of("GroupRolloutControlResult",id,id,result));
        rollout.controlResult(DomainEvent.of("GroupRolloutControlResult",id,id,
                new GroupRolloutControl.Result(control,GroupRolloutControl.Outcome.TOO_LATE,4)));
        var failed = new GroupRolloutEvent(cmd.commandId(),id,project,cmd.environment(),1,4,
                GroupRolloutEvent.Phase.ROLLBACK_FAILED,List.of("app-2"),null,services,GroupRolloutEvent.Failure.CANCELLED);
        rollout.receive(DomainEvent.of("GroupRolloutEvent",id,id,failed));
        command(path+"/cancel","new-cancel","").andExpect(status().isConflict());
        command(retry+"3","stale","").andExpect(status().isConflict());
        command(retry+"4","cancel","").andExpect(status().isConflict());
        command(retry+"4","retry-rollback","").andExpect(status().isAccepted());
        command(retry+"4","retry-rollback","").andExpect(status().isAccepted());
        read(id,owner).andExpect(jsonPath("$.data.status").value("BUILD_SUCCEEDED"))
                .andExpect(jsonPath("$.data.rolloutControls[0].operation").value("RETRY_ROLLBACK"))
                .andExpect(jsonPath("$.data.rolloutControls[1].outcome").value("APPLIED"))
                .andExpect(jsonPath("$.data.rolloutControls[1].decisionRevision").value(3));
        assertEquals(2,db.queryForObject("""
                select count(*) from deployment_outbox_events where topic='group.rollout.controls'
                and partition_key=?
                """,Integer.class,id.toString()));
        new DeploymentOutboxPublisher(outbox,kafka,json,transactions,500,30,5).claimAndPublishBatch();
    }

    @Test
    void concurrentFinalResultsAndRelayRestartProduceOneSharedCommand() throws Exception {
        var id = draft();
        String ref = "s2d-secret://" + UUID.randomUUID() + "/TOKEN";
        String request = APPROVE.replace("\"manifestVersion\"", "\"rollout\":true,\"manifestVersion\"")
                .replace("\"visibility\"", "\"readyAfter\":[\"app-2\"],\"configRefs\":{\"TOKEN\":\"" + ref + "\"},\"visibility\"");
        command("/" + id + "/approve", "invalid", request.replace(ref, "raw")).andExpect(status().isBadRequest());
        command("/" + id + "/approve", "deploy", request).andExpect(status().isAccepted());
        assertEquals(2, scheduler(2).dispatch());
        var batch = jobs(id);
        assertFalse(json.writeValueAsString(batch).contains(ref));
        var a = success(batch.getFirst(), DIGEST);
        var b = success(batch.getLast(), DIGEST);
        var gate = new CyclicBarrier(3);
        try (var pool = Executors.newFixedThreadPool(3)) {
            var calls = List.of(a, b, a).stream().map(event -> pool.submit(() -> {
                gate.await();
                results.receive(event);
                return true;
            })).toList();
            for (var call : calls) assertTrue(call.get());
        }
        assertEquals(2, db.queryForObject("""
                select count(*) from deployment_inbox_events where consumer_name='release-build-results'
                and event_id in (?,?)
                """, Integer.class, a.eventId(), b.eventId()));
        assertEquals(1, infrastructure(id));
        assertEquals(0, scheduler(2).dispatch());
        results.receive(success(batch.getFirst(), DIGEST));
        assertEquals(1, infrastructure(id));
        var payload = outbox(id, "GroupInfrastructureRequestedEvent", JsonNode.class);
        assertEquals(2, payload.path("images").size());
        assertEquals("PUBLIC", payload.at("/workloads/app-1/visibility").asText());
        assertEquals("INTERNAL", payload.at("/workloads/app-2/visibility").asText());
        assertEquals(8080, payload.at("/workloads/app-1/port").asInt());
        assertEquals(ref, payload.at("/workloads/app-1/configRefs/TOKEN").asText());
        assertEquals("READY",payload.at("/workloads/app-1/requires/app-2").asText());
        var cmd = json.treeToValue(payload,GroupInfrastructureRequestedEvent.class);
        var services = new java.util.TreeMap<String,GroupRolloutEvent.Service>();
        cmd.images().forEach((key,image) -> services.put(key,new GroupRolloutEvent.Service(image,
                GroupRolloutEvent.Status.READY,GroupRolloutEvent.Health.HEALTHY,null)));
        String oldImage = cmd.images().get("app-1").replace(DIGEST,"sha256:"+"a".repeat(64));
        var before = new GroupInfrastructureResultEvent.Stable(UUID.randomUUID(),UUID.randomUUID(),
                Map.of("app-1",oldImage,"app-2",cmd.images().get("app-2")));
        for (long revision : new long[]{2,1,2,3,4}) {
            var progress = new GroupRolloutEvent(revision==3 ? UUID.randomUUID() : cmd.commandId(),id,project,
                    cmd.environment(),1,revision,GroupRolloutEvent.Phase.HEALTHY,List.of("app-2","app-1"),null,
                    revision==4 ? java.util.Map.of() : services,null,before);
            rollout.receive(DomainEvent.of("GroupRolloutEvent",id,id,progress));
        }
        read(id,owner).andExpect(jsonPath("$.data.status").value("BUILD_SUCCEEDED"))
                .andExpect(jsonPath("$.data.rollout.revision").value(2))
                .andExpect(jsonPath("$.data.rollout.previous.releaseGroupId").value(before.releaseGroupId().toString()))
                .andExpect(jsonPath("$.data.rollout.previous.images.app-1").value(oldImage))
                .andExpect(jsonPath("$.data.rollout.services.app-1.health").value("HEALTHY"));
        checkRuntimeReport(cmd,oldImage);
        var origin = payload.at("/workloads/app-1/origin");
        assertEquals(id.toString(), origin.at("/group/releaseGroupId").asText());
        assertEquals(project.toString(), origin.at("/source/projectId").asText());
        assertEquals(batch.stream().filter(j -> "app-1".equals(j.group().serviceKey())).findFirst()
                .orElseThrow().buildJobId().toString(), origin.path("buildJobId").asText());
        assertTrue(payload.at("/images/app-1").asText().endsWith("@" + DIGEST));
        assertFalse(payload.toString().contains("s3://"));
        var relay = new DeploymentOutboxPublisher(outbox, kafka, json, transactions, 500, 30, 5);
        assertTrue(relay.claimAndPublishBatch() > 0);
        var restarted = new DeploymentOutboxPublisher(outbox, kafka, json, transactions, 500, 30, 5);
        assertEquals(0, restarted.claimAndPublishBatch());
        assertEquals(2, jobs(id).size());
    }

    private ResultActions runtime(UUID id, String subject, String query) throws Exception {
        return mvc.perform(get(URL+"/"+id+"/runtime"+query).header(GatewayHop.KEY_HEADER,KEY)
                .header(GatewayHop.SUBJECT_HEADER,subject));
    }

    private void checkRuntimeReport(GroupInfrastructureRequestedEvent cmd, String oldImage) throws Exception {
        UUID id = cmd.releaseGroupId();
        runtime(id,owner,"").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.samples").isEmpty());
        var until = Instant.now();
        for (int offset : new int[]{0,-15,0,15}) {
            var services = new java.util.TreeMap<String,GroupRuntimeSample.Service>();
            cmd.images().forEach((key,image) -> {
                boolean api = key.equals("app-1");
                services.put(key,new GroupRuntimeSample.Service(offset==15 ? oldImage : image,
                        GroupRuntimeSample.State.RUNNING,GroupRuntimeSample.Health.HEALTHY,api ? 12.5 : 4.0,
                        2048L,api ? 0 : 1,api ? new GroupRuntimeSample.Counts(3,1,90)
                        : new GroupRuntimeSample.Counts(1,0,10),null,List.of(),false));
            });
            var sample = new GroupRuntimeSample(cmd.commandId(),id,project,cmd.environment(),1,
                    until.plusSeconds(offset-15),until.plusSeconds(offset),services);
            runtimeEvents.sample(DomainEvent.of("GroupRuntimeSample",id,id,json.convertValue(sample,Map.class)));
        }
        var alert = new GroupRuntimeAlert(cmd.commandId(),id,project,cmd.environment(),1,2,until,
                GroupRuntimeAlert.Reason.ROLLOUT_TIMEOUT);
        runtimeEvents.alert(DomainEvent.of("GroupRuntimeAlert",id,id,alert));
        runtimeEvents.alert(DomainEvent.of("GroupRuntimeAlert",id,id,alert));
        var foreign = new GroupRuntimeAlert(cmd.commandId(),id,UUID.randomUUID(),cmd.environment(),1,3,until,
                GroupRuntimeAlert.Reason.ROLLBACK_FAILED);
        runtimeEvents.alert(DomainEvent.of("GroupRuntimeAlert",id,id,foreign));
        runtime(id,owner,"").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.samples.length()").value(2))
                .andExpect(jsonPath("$.data.samples[0].cpuPercent").value(16.5))
                .andExpect(jsonPath("$.data.samples[0].memoryBytes").value(4096))
                .andExpect(jsonPath("$.data.samples[0].restartCount").value(1))
                .andExpect(jsonPath("$.data.samples[0].ingress.averageLatencyMs").value(25.0))
                .andExpect(jsonPath("$.data.samples[0].ingress.errorRate").value(0.25))
                .andExpect(jsonPath("$.data.alerts.length()").value(1))
                .andExpect(jsonPath("$.data.digestHistory[0].previousImages.app-1").value(oldImage));
        runtime(id,owner,"?serviceKey=app-1&limit=1").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.samples.length()").value(1))
                .andExpect(jsonPath("$.data.samples[0].services.app-2").doesNotExist())
                .andExpect(jsonPath("$.data.samples[0].ingress.averageLatencyMs").value(30.0))
                .andExpect(jsonPath("$.data.digestHistory[0].images.app-2").doesNotExist());
        runtime(id,owner,"?serviceKey=unknown").andExpect(status().isNotFound());
        runtime(id,owner,"?limit=61").andExpect(status().isBadRequest());
        runtime(id,"other","").andExpect(status().isForbidden());
        db.update("delete from release_project_grants where project_id=?",project);
        runtime(id,owner,"").andExpect(status().isForbidden());
    }

    @Test
    void cancellationCanFinishAtDeadlineWithoutWorkerResponse() throws Exception {
        var id = draft();
        command("/" + id + "/approve", "approve", APPROVE).andExpect(status().isAccepted());
        assertEquals(1, scheduler(1).dispatch());
        var job = jobs(id).getFirst();
        command("/" + id + "/cancel", "stop", "").andExpect(status().isAccepted());
        db.update("update release_build_attempts set deadline_at=now()-interval '1 minute' where job_id=?",
                job.buildJobId());
        assertEquals(0, scheduler(1).dispatch());
        results.receive(success(job, DIGEST));
        read(id, owner).andExpect(jsonPath("$.data.status").value("CANCELLED"))
                .andExpect(jsonPath("$.data.statusCounts.CANCELLED").value(2));
        assertEquals(0, infrastructure(id));
    }
    @Test
    void rollbackLosesNeitherLastResultNorSlotAndRedeliveryCommitsOnce() throws Exception {
        UUID id = draft();
        String request = APPROVE.replace("\"manifestVersion\"", "\"rollout\":true,\"manifestVersion\"");
        command("/" + id + "/approve", "approve", request).andExpect(status().isAccepted());
        assertEquals(2, scheduler(2).dispatch());
        var batch = jobs(id);
        results.receive(success(batch.getFirst(), DIGEST));
        assertEquals(0, infrastructure(id));
        var last = success(batch.getLast(), DIGEST);
        transactions.executeWithoutResult(tx -> {
            results.receive(last);
            assertEquals(1, db.queryForObject("select count(*) from release_transitions where release_group_id=?",
                    Integer.class, id));
            tx.setRollbackOnly();
        });
        assertEquals(0, db.queryForObject("select count(*) from deployment_inbox_events where event_id=?",
                Integer.class, last.eventId()));
        assertEquals(0, infrastructure(id));
        read(id, owner).andExpect(jsonPath("$.data.statusCounts.BUILDING").value(1))
                .andExpect(jsonPath("$.data.statusCounts.BUILD_SUCCEEDED").value(1));
        results.receive(last);
        assertEquals(1, infrastructure(id));
    }

    @Test
    void failedProducerBlocksTransitiveConsumersAndNeverRequestsRollout() throws Exception {
        UUID id = draft();
        String path = "/" + id + "/approve";
        String chain = IMAGE_DEPENDENCY.replace("\"manifestVersion\"", "\"rollout\":true,\"manifestVersion\"")
                .replace("\"overrides\":{", "\"overrides\":{\"app-3\":{\"imageInputs\":{\"S2D_IMAGE_API\":\"app-2\"}},");
        String cycle = chain.replace("\"overrides\":{", "\"overrides\":{\"app-1\":{\"imageInputs\":{\"S2D_IMAGE_C\":\"app-3\"}},");
        command(path, "cycle", cycle).andExpect(status().isBadRequest());
        command(path, "approve", chain).andExpect(status().isAccepted());
        assertEquals(1, scheduler(2).dispatch());
        var job = jobs(id).getFirst();
        results.receive(DomainEvent.of("BuildFailedEvent", job.deploymentId(), id,
                new BuildFailedEvent(job.buildJobId(), job.deploymentId(), job.stageExecutionId(), project,
                        "PRIVATE_TOKEN", null, null, Instant.now(), job.group())));
        read(id, owner).andExpect(jsonPath("$.data.status").value("BUILD_FAILED"))
                .andExpect(jsonPath("$.data.children[0].errorCode").value("BUILD_FAILED"))
                .andExpect(jsonPath("$.data.statusCounts.BLOCKED").value(2))
                .andExpect(jsonPath("$.data.children[2].blockedBy[0]").value("app-2"));
        assertEquals(0, infrastructure(id));
        command("/" + id + "/cancel", "stop", "").andExpect(status().isAccepted());
        read(id, owner).andExpect(jsonPath("$.data.statusCounts.CANCELLED").value(2));
    }
    @Test
    void rolloutDisabledRejectsApprovalAndInvalidResultsCannotReleaseCapacity() throws Exception {
        var id = draft();
        var disabled = new ReleaseGroupService(releases, runtimeStore, commands, java.time.Clock.systemUTC(), 15, false, reusePlanner);
        var approval = json.readValue(APPROVE.replace("\"manifestVersion\"", "\"rollout\":true,\"manifestVersion\""),
                ReleasePolicy.Approve.class);
        var error = assertThrows(ReleaseException.class, () -> transactions.execute(tx ->
                disabled.approve(id, owner, "disabled", approval)));
        assertEquals("ROLLOUT_DISABLED", error.getMessage());
        read(id, owner).andExpect(jsonPath("$.data.status").value("AWAITING_APPROVAL"));
        command("/" + id + "/approve", "approve", APPROVE).andExpect(status().isAccepted());
        assertEquals(1, scheduler(1).dispatch());
        var job = jobs(id).getFirst();
        var payload = success(job, DIGEST).payload();
        for (String field : List.of("buildJobId", "stageExecutionId", "projectId")) {
            com.fasterxml.jackson.databind.node.ObjectNode altered = json.valueToTree(payload);
            altered.put(field, UUID.randomUUID().toString());
            var wrong = DomainEvent.of("BuildCompletedEvent", job.deploymentId(), id, altered);
            results.receive(wrong);
            assertEquals("IGNORED", db.queryForObject(
                    "select outcome from deployment_inbox_events where event_id=?", String.class, wrong.eventId()));
        }
        results.receive(DomainEvent.of("BuildFailedEvent", job.deploymentId(), id,
                Map.of("buildJobId", "TOKEN=private")));
        assertEquals(0, scheduler(1).dispatch());
        results.receive(success(job, DIGEST));
        assertEquals(1, scheduler(1).dispatch());
        results.receive(success(jobs(id).getLast(), DIGEST));
        assertEquals(0, infrastructure(id));
    }

    @Test
    void partialPolicyReleasesEligibleSubsetBlocksBuildAndStartupDependentsAndSupportsRetry() throws Exception {
        UUID id = draft();
        String partialApproval = """
                {"manifestVersion":1,"selectedServices":["app-1","app-2","app-3","app-4"],
                 "failurePolicy":"PARTIAL","maxParallelBuilds":4,"rollout":true,
                 "overrides":{
                   "app-1":{"readyAfter":["app-2"]},
                   "app-3":{"imageInputs":{"S2D_IMAGE_BASE":"app-2"}},
                   "app-4":{"visibility":"PUBLIC"}
                 }}
                """;
        command("/" + id + "/approve", "approve-partial", partialApproval).andExpect(status().isAccepted());
        assertEquals(3, scheduler(4).dispatch()); // app-1, app-2, app-4 dispatched; app-3 waits on app-2

        var dispatched = jobs(id);
        var app1 = dispatched.stream().filter(j -> "app-1".equals(j.group().serviceKey())).findFirst().orElseThrow();
        var app2 = dispatched.stream().filter(j -> "app-2".equals(j.group().serviceKey())).findFirst().orElseThrow();
        var app4 = dispatched.stream().filter(j -> "app-4".equals(j.group().serviceKey())).findFirst().orElseThrow();

        // app-2 fails, app-1 (readyAfter app-2) and app-4 (independent) succeed
        results.receive(DomainEvent.of("BuildFailedEvent", app2.deploymentId(), id,
                new BuildFailedEvent(app2.buildJobId(), app2.deploymentId(), app2.stageExecutionId(), project,
                        "DOCKER_BUILD_FAILED", null, null, Instant.now(), app2.group())));
        results.receive(success(app1, DIGEST));
        results.receive(success(app4, DIGEST));

        read(id, owner).andExpect(jsonPath("$.data.status").value("PARTIALLY_FAILED"))
                .andExpect(jsonPath("$.data.errorCode").value("PARTIAL_SERVICE_BUILD_FAILED"))
                .andExpect(jsonPath("$.data.statusCounts.BUILD_SUCCEEDED").value(2))
                .andExpect(jsonPath("$.data.statusCounts.FAILED").value(1))
                .andExpect(jsonPath("$.data.statusCounts.BLOCKED").value(1))
                .andExpect(jsonPath("$.data.blockingServices.length()").value(2));

        // Exactly 1 infrastructure command emitted containing ONLY independent app-4 (excluding failed app-2, build-blocked app-3, and readyAfter-blocked app-1)
        assertEquals(1, infrastructure(id));
        String infraPayload = db.queryForObject("""
                select payload from deployment_outbox_events
                where topic='group.infrastructure.events' and partition_key=?
                """, String.class, id.toString());
        JsonNode infraCmd = json.readTree(infraPayload).path("payload");
        UUID commandId = UUID.fromString(infraCmd.path("commandId").asText());
        assertEquals(1, infraCmd.path("images").size());
        assertTrue(infraCmd.path("images").has("app-4"));
        assertFalse(infraCmd.path("images").has("app-1"));
        assertFalse(infraCmd.path("images").has("app-2"));
        assertFalse(infraCmd.path("images").has("app-3"));
        assertEquals(1, infraCmd.path("workloads").size());
        assertTrue(infraCmd.path("workloads").has("app-4"));

        // Rollout STARTING for app-4 is recorded; retry is blocked while rollout is active, cancel is allowed
        String app4Image = infraCmd.at("/images/app-4").asText();
        var starting = new GroupRolloutEvent(commandId, id, project, "dev", 1, 1, GroupRolloutEvent.Phase.STARTING,
                List.of("app-4"), "app-4", Map.of("app-4",
                new GroupRolloutEvent.Service(app4Image, GroupRolloutEvent.Status.STARTING,
                        GroupRolloutEvent.Health.CHECKING, Instant.now().plusSeconds(60))), null);
        rollout.receive(DomainEvent.of("GroupRolloutEvent", id, id, starting));
        read(id, owner).andExpect(jsonPath("$.data.rollout.phase").value("STARTING"));

        command("/" + id + "/services/app-2/retry", "retry-while-active", "").andExpect(status().isConflict());
        command("/" + id + "/cancel", "cancel-partial-rollout", "").andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.controlRequestId").isNotEmpty());

        // Rollout finishes HEALTHY and runtime sample for app-4 is accepted
        var healthy = new GroupRolloutEvent(commandId, id, project, "dev", 1, 2, GroupRolloutEvent.Phase.HEALTHY,
                List.of("app-4"), null, Map.of("app-4",
                new GroupRolloutEvent.Service(app4Image, GroupRolloutEvent.Status.READY,
                        GroupRolloutEvent.Health.HEALTHY, null)), null);
        rollout.receive(DomainEvent.of("GroupRolloutEvent", id, id, healthy));
        var sample = new GroupRuntimeSample(commandId, id, project, "dev", 1,
                Instant.now().minusSeconds(15), Instant.now(), Map.of("app-4",
                new GroupRuntimeSample.Service(app4Image, GroupRuntimeSample.State.RUNNING,
                        GroupRuntimeSample.Health.HEALTHY, 5.0, 2048L, 0,
                        new GroupRuntimeSample.Counts(2, 0, 20), new GroupRuntimeSample.Counts(1, 0, 5), List.of(), false)));
        runtimeEvents.sample(DomainEvent.of("GroupRuntimeSample", id, id, json.convertValue(sample, Map.class)));
        runtime(id, owner, "").andExpect(status().isOk())
                .andExpect(jsonPath("$.data.samples.length()").value(1))
                .andExpect(jsonPath("$.data.digestHistory[0].phase").value("HEALTHY"))
                .andExpect(jsonPath("$.data.digestHistory[0].images.app-4").value(app4Image));

        // Once rollout is terminal, failed app-2 can be retried, unblocking app-3 and reaching BUILD_SUCCEEDED
        command("/" + id + "/services/app-2/retry", "retry-app2", "").andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.status").value("APPROVED"));
        assertEquals(1, scheduler(4).dispatch());
        var retryApp2 = jobs(id).stream()
                .filter(j -> "app-2".equals(j.group().serviceKey()) && !j.buildJobId().equals(app2.buildJobId()))
                .findFirst().orElseThrow();
        results.receive(success(retryApp2, DIGEST));
        assertEquals(1, scheduler(4).dispatch()); // app-3 unblocked now
        var app3 = jobs(id).stream().filter(j -> "app-3".equals(j.group().serviceKey())).findFirst().orElseThrow();
        results.receive(success(app3, DIGEST));

        read(id, owner).andExpect(jsonPath("$.data.status").value("BUILD_SUCCEEDED"))
                .andExpect(jsonPath("$.data.statusCounts.BUILD_SUCCEEDED").value(4));
        assertEquals(1, infrastructure(id)); // single transition guard preserved
    }

    @Test
    void partialPolicyWithZeroEligibleServicesFailsGroupWithoutInfrastructure() throws Exception {
        UUID id = draft();
        String partialAllBlocked = """
                {"manifestVersion":1,"selectedServices":["app-1","app-2"],
                 "failurePolicy":"PARTIAL","maxParallelBuilds":2,"rollout":true,
                 "overrides":{"app-1":{"readyAfter":["app-2"]}}}
                """;
        command("/" + id + "/approve", "approve-zero-eligible", partialAllBlocked).andExpect(status().isAccepted());
        assertEquals(2, scheduler(2).dispatch());
        var dispatched = jobs(id);
        var app1 = dispatched.stream().filter(j -> "app-1".equals(j.group().serviceKey())).findFirst().orElseThrow();
        var app2 = dispatched.stream().filter(j -> "app-2".equals(j.group().serviceKey())).findFirst().orElseThrow();

        results.receive(DomainEvent.of("BuildFailedEvent", app2.deploymentId(), id,
                new BuildFailedEvent(app2.buildJobId(), app2.deploymentId(), app2.stageExecutionId(), project,
                        "DOCKER_BUILD_FAILED", null, null, Instant.now(), app2.group())));
        results.receive(success(app1, DIGEST));

        // app-1 requires app-2 at startup, so 0 services are eligible for release -> BUILD_FAILED, 0 infra commands
        read(id, owner).andExpect(jsonPath("$.data.status").value("BUILD_FAILED"))
                .andExpect(jsonPath("$.data.errorCode").value("SERVICE_BUILD_FAILED"));
        assertEquals(0, infrastructure(id));
    }

    @Test
    void polyrepoPinsMultipleSnapshotsPerCommitBuildsEachFromOwnRepoAndEnforcesPerRepoGrants() throws Exception {
        String repoApi = "https://github.com/example/poly-api.git";
        String repoWorker = "https://github.com/example/poly-worker.git";
        String commitA = "a".repeat(40);
        String commitB = "b".repeat(40);
        String checksumA = "1".repeat(64);
        String checksumB = "2".repeat(64);

        String polyCreate = """
                {"projectId":"%s","environment":"dev","sources":[
                  {"sourceKey":"api","repositoryUrl":"%s","branch":"main","commitHash":"%s"},
                  {"sourceKey":"worker","repositoryUrl":"%s","branch":"release","commitHash":"%s"}
                ]}
                """.formatted(project, repoApi, commitA, repoWorker, commitB);

        // Missing grant on repoWorker must block group creation (403)
        db.update("insert into release_project_grants values (?, 'dev', ?, ?)", project, owner, repoApi);
        command("", "poly-missing-grant", polyCreate).andExpect(status().isForbidden());

        // Granting repoWorker allows creation and enqueues 2 independent SourceFetchRequestedEvent commands
        db.update("insert into release_project_grants values (?, 'dev', ?, ?)", project, owner, repoWorker);
        var created = data(command("", "poly-create", polyCreate).andExpect(status().isAccepted()));
        UUID groupId = UUID.fromString(created.path("id").asText());
        assertEquals("FETCHING_SOURCE", created.path("status").asText());

        var sources = releases.sources(groupId);
        assertEquals(2, sources.size());
        var srcApi = sources.stream().filter(s -> "api".equals(s.sourceKey())).findFirst().orElseThrow();
        var srcWorker = sources.stream().filter(s -> "worker".equals(s.sourceKey())).findFirst().orElseThrow();
        assertNotEquals(srcApi.fetchCommandId(), srcWorker.fetchCommandId());

        // Deliver SourceFetchedEvent for each repo with distinct commit, snapshot, checksum, and expiry
        var expiryApi = Instant.now().plusSeconds(3600);
        var expiryWorker = Instant.now().plusSeconds(1800);
        events.source(DomainEvent.of("SourceFetchedEvent", srcApi.fetchDeploymentId(), srcApi.fetchDeploymentId(),
                new SourceFetchedEvent(srcApi.fetchCommandId(), srcApi.fetchDeploymentId(), srcApi.stageId(), project,
                        repoApi, "main", commitA, "S3", "s3://snapshots/poly-api.tar.gz", checksumA, 1024L,
                        Instant.now(), expiryApi)));
        events.source(DomainEvent.of("SourceFetchedEvent", srcWorker.fetchDeploymentId(), srcWorker.fetchDeploymentId(),
                new SourceFetchedEvent(srcWorker.fetchCommandId(), srcWorker.fetchDeploymentId(), srcWorker.stageId(), project,
                        repoWorker, "release", commitB, "S3", "s3://snapshots/poly-worker.tar.gz", checksumB, 2048L,
                        Instant.now(), expiryWorker)));

        read(groupId, owner).andExpect(jsonPath("$.data.status").value("ANALYZING"));

        // Deliver ManifestProposedEvent for api first -> group waits in ANALYZING until worker finishes
        var analysisApi = outboxPayload(srcApi.fetchDeploymentId(), "ManifestAnalysisRequestedEvent", ManifestAnalysisRequestedEvent.class);
        var analysisWorker = outboxPayload(srcWorker.fetchDeploymentId(), "ManifestAnalysisRequestedEvent", ManifestAnalysisRequestedEvent.class);

        var apiSvc = new ServiceDefinition("app", ServiceDefinition.Kind.APPLICATION,
                BuildPlanDto.existingDockerfile(srcApi.fetchCommandId(), ".", ".", "Dockerfile", 8080),
                List.of(), List.of(), List.of(), ServiceDefinition.Visibility.INTERNAL, null, Map.of());
        events.manifest(DomainEvent.of("ManifestProposedEvent", srcApi.fetchDeploymentId(), groupId,
                new ManifestProposedEvent(analysisApi.analysis(),
                        new DeploymentManifest(1, 1, analysisApi.source(), List.of(apiSvc)),
                        List.of(), Instant.now(), Map.of("app", HASH))));
        read(groupId, owner).andExpect(jsonPath("$.data.status").value("ANALYZING"));

        // Deliver ManifestProposedEvent for worker -> unified multi-snapshot manifest transitions to AWAITING_APPROVAL
        var workerSvc = new ServiceDefinition("app", ServiceDefinition.Kind.WORKER,
                BuildPlanDto.existingDockerfile(srcWorker.fetchCommandId(), ".", ".", "Dockerfile", 8081),
                List.of(), List.of(), List.of(), ServiceDefinition.Visibility.INTERNAL, null, Map.of());
        events.manifest(DomainEvent.of("ManifestProposedEvent", srcWorker.fetchDeploymentId(), groupId,
                new ManifestProposedEvent(analysisWorker.analysis(),
                        new DeploymentManifest(1, 1, analysisWorker.source(), List.of(workerSvc)),
                        List.of(), Instant.now(), Map.of("app", "v1:" + "b".repeat(64)))));

        read(groupId, owner)
                .andExpect(jsonPath("$.data.status").value("AWAITING_APPROVAL"))
                .andExpect(jsonPath("$.data.proposal.draft.services.length()").value(2))
                .andExpect(jsonPath("$.data.proposal.draft.sources.api.commitHash").value(commitA))
                .andExpect(jsonPath("$.data.proposal.draft.sources.worker.commitHash").value(commitB));

        // Revoking access to ONE repository immediately denies reading/approving the polyrepo group
        db.update("delete from release_project_grants where project_id=? and repository_url=?", project, repoWorker);
        read(groupId, owner).andExpect(status().isForbidden());
        db.update("insert into release_project_grants values (?, 'dev', ?, ?)", project, owner, repoWorker);

        // Approve both services with rollout=true and readyAfter across repositories
        String approvePoly = """
                {"manifestVersion":1,"selectedServices":["api","worker"],"failurePolicy":"ALL_OR_NOTHING",
                 "maxParallelBuilds":2,"rollout":true,
                 "overrides":{"api":{"visibility":"PUBLIC","readyAfter":["worker"]}}}
                """;
        command("/" + groupId + "/approve", "poly-approve", approvePoly).andExpect(status().isAccepted());

        // Multi-commit trust pin dispatches both jobs, each bound to its own repository and snapshot
        var multiPinScheduler = new ReleaseBuildScheduler(releases, builds, commands, transactions,
                java.time.Clock.systemUTC(), project + "@" + commitA + "," + project + "@" + commitB, 4, 15);
        assertEquals(2, multiPinScheduler.dispatch());

        var dispatched = jobs(groupId);
        var jobApi = dispatched.stream().filter(j -> "api".equals(j.group().serviceKey())).findFirst().orElseThrow();
        var jobWorker = dispatched.stream().filter(j -> "worker".equals(j.group().serviceKey())).findFirst().orElseThrow();
        assertEquals(repoApi, jobApi.repositoryUrl());
        assertEquals(commitA, jobApi.commitHash());
        assertEquals(srcApi.fetchCommandId(), jobApi.sourceSnapshotId());
        assertEquals(checksumA, jobApi.archiveChecksum());
        assertEquals(repoWorker, jobWorker.repositoryUrl());
        assertEquals(commitB, jobWorker.commitHash());
        assertEquals(srcWorker.fetchCommandId(), jobWorker.sourceSnapshotId());
        assertEquals(checksumB, jobWorker.archiveChecksum());

        // Complete both builds and verify GroupInfrastructureRequestedEvent carries per-service repository origin
        results.receive(success(jobApi, DIGEST));
        results.receive(success(jobWorker, "sha256:" + "9".repeat(64)));

        read(groupId, owner).andExpect(jsonPath("$.data.status").value("BUILD_SUCCEEDED"));
        assertEquals(1, infrastructure(groupId));
        var infraPayload = outbox(groupId, "GroupInfrastructureRequestedEvent", JsonNode.class);
        assertEquals(commitA, infraPayload.at("/workloads/api/origin/source/commitHash").asText());
        assertEquals(srcApi.fetchCommandId().toString(), infraPayload.at("/workloads/api/origin/source/sourceSnapshotId").asText());
        assertEquals(commitB, infraPayload.at("/workloads/worker/origin/source/commitHash").asText());
        assertEquals(srcWorker.fetchCommandId().toString(), infraPayload.at("/workloads/worker/origin/source/sourceSnapshotId").asText());
    }

    @Test
    void polyrepoFailsWholeGroupAtomicallyWhenOneRepositoryFailsWithoutMixingSnapshots() throws Exception {
        String repoApi = "https://github.com/example/fail-api.git";
        String repoWorker = "https://github.com/example/fail-worker.git";
        db.update("insert into release_project_grants values (?, 'dev', ?, ?), (?, 'dev', ?, ?)",
                project, owner, repoApi, project, owner, repoWorker);
        String polyCreate = """
                {"projectId":"%s","environment":"dev","sources":[
                  {"sourceKey":"api","repositoryUrl":"%s","branch":"main"},
                  {"sourceKey":"worker","repositoryUrl":"%s","branch":"main"}
                ]}
                """.formatted(project, repoApi, repoWorker);
        UUID groupId = UUID.fromString(data(command("", "poly-fail-create", polyCreate).andExpect(status().isAccepted()))
                .path("id").asText());

        var sources = releases.sources(groupId);
        var srcApi = sources.stream().filter(s -> "api".equals(s.sourceKey())).findFirst().orElseThrow();
        var srcWorker = sources.stream().filter(s -> "worker".equals(s.sourceKey())).findFirst().orElseThrow();

        // api fetches and proposes cleanly
        events.source(DomainEvent.of("SourceFetchedEvent", srcApi.fetchDeploymentId(), srcApi.fetchDeploymentId(),
                new SourceFetchedEvent(srcApi.fetchCommandId(), srcApi.fetchDeploymentId(), srcApi.stageId(), project,
                        repoApi, "main", "c".repeat(40), "S3", "s3://snapshots/ok-api.tar.gz", "3".repeat(64), 512L,
                        Instant.now(), Instant.now().plusSeconds(3600))));
        var analysisApi = outboxPayload(srcApi.fetchDeploymentId(), "ManifestAnalysisRequestedEvent", ManifestAnalysisRequestedEvent.class);
        var apiSvc = new ServiceDefinition("api", ServiceDefinition.Kind.APPLICATION,
                BuildPlanDto.existingDockerfile(srcApi.fetchCommandId(), ".", ".", "Dockerfile", 8080),
                List.of(), List.of(), List.of(), ServiceDefinition.Visibility.INTERNAL, null, Map.of());
        events.manifest(DomainEvent.of("ManifestProposedEvent", srcApi.fetchDeploymentId(), groupId,
                new ManifestProposedEvent(analysisApi.analysis(),
                        new DeploymentManifest(1, 1, analysisApi.source(), List.of(apiSvc)),
                        List.of(), Instant.now(), Map.of())));

        // worker fails source fetch -> entire group fails atomically, no manifest created
        events.source(DomainEvent.of("SourceFetchFailedEvent", srcWorker.fetchDeploymentId(), srcWorker.fetchDeploymentId(),
                new com.source2deploy.event.source.SourceFetchFailedEvent(
                        srcWorker.fetchCommandId(), srcWorker.fetchDeploymentId(), srcWorker.stageId(), project,
                        "GIT_FETCH_FAILED", "Repository unreachable", Instant.now())));

        read(groupId, owner).andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.errorCode").value("GIT_FETCH_FAILED"))
                .andExpect(jsonPath("$.data.proposal").isEmpty());
        assertEquals(0, db.queryForObject("select count(*) from release_manifests where release_group_id=?",
                Integer.class, groupId));

        // Late successful fetch for worker must be ignored and never revive or mix snapshots
        events.source(DomainEvent.of("SourceFetchedEvent", srcWorker.fetchDeploymentId(), srcWorker.fetchDeploymentId(),
                new SourceFetchedEvent(srcWorker.fetchCommandId(), srcWorker.fetchDeploymentId(), srcWorker.stageId(), project,
                        repoWorker, "main", "d".repeat(40), "S3", "s3://snapshots/late-worker.tar.gz", "4".repeat(64), 512L,
                        Instant.now(), Instant.now().plusSeconds(3600))));
        read(groupId, owner).andExpect(jsonPath("$.data.status").value("FAILED"));
        assertEquals(0, db.queryForObject("select count(*) from release_manifests where release_group_id=?",
                Integer.class, groupId));
    }

    @Test
    void polyrepoRejectsDuplicateServiceKeysAcrossRepositories() throws Exception {
        String repoOne = "https://github.com/example/dup-one.git";
        String repoTwo = "https://github.com/example/dup-two.git";
        db.update("insert into release_project_grants values (?, 'dev', ?, ?), (?, 'dev', ?, ?)",
                project, owner, repoOne, project, owner, repoTwo);
        String polyCreate = """
                {"projectId":"%s","environment":"dev","sources":[
                  {"sourceKey":"one","repositoryUrl":"%s","branch":"main"},
                  {"sourceKey":"two","repositoryUrl":"%s","branch":"main"}
                ]}
                """.formatted(project, repoOne, repoTwo);
        UUID groupId = UUID.fromString(data(command("", "poly-dup-create", polyCreate).andExpect(status().isAccepted()))
                .path("id").asText());

        for (var src : releases.sources(groupId)) {
            events.source(DomainEvent.of("SourceFetchedEvent", src.fetchDeploymentId(), src.fetchDeploymentId(),
                    new SourceFetchedEvent(src.fetchCommandId(), src.fetchDeploymentId(), src.stageId(), project,
                            src.repositoryUrl(), "main", "e".repeat(40), "S3", "s3://snapshots/" + src.sourceKey() + ".tar.gz",
                            "5".repeat(64), 512L, Instant.now(), Instant.now().plusSeconds(3600))));
            var req = outboxPayload(src.fetchDeploymentId(), "ManifestAnalysisRequestedEvent", ManifestAnalysisRequestedEvent.class);
            var svc = new ServiceDefinition("orders", ServiceDefinition.Kind.APPLICATION,
                    BuildPlanDto.existingDockerfile(src.fetchCommandId(), ".", ".", "Dockerfile", 8080),
                    List.of(), List.of(), List.of(), ServiceDefinition.Visibility.INTERNAL, null, Map.of());
            events.manifest(DomainEvent.of("ManifestProposedEvent", src.fetchDeploymentId(), groupId,
                    new ManifestProposedEvent(req.analysis(),
                            new DeploymentManifest(1, 1, req.source(), List.of(svc)),
                            List.of(), Instant.now(), Map.of())));
        }

        read(groupId, owner).andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.errorCode").value("DUPLICATE_SERVICE_KEY"));
        assertEquals(0, db.queryForObject("select count(*) from release_manifests where release_group_id=?",
                Integer.class, groupId));
    }

    @Test
    void syncsProjectGrantsWithIdempotencyAndMonotonicRevisionFencing() throws Exception {
        UUID syncedProject = UUID.randomUUID();
        String syncedUser = "synced-user-" + UUID.randomUUID();
        String syncedRepo = "https://github.com/example/synced-app.git";
        String createBody = """
                {"projectId":"%s","repositoryUrl":"%s","branch":"main","environment":"dev"}
                """.formatted(syncedProject, syncedRepo);

        // Before grant sync -> 403 Forbidden
        mvc.perform(post(URL)
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, syncedUser)
                        .header("Idempotency-Key", "sync-before-" + syncedProject)
                        .contentType("application/json")
                        .content(createBody))
                .andExpect(status().isForbidden());

        // Deliver GRANTED (revision 1) -> user can create release group immediately
        var grantRev1 = DomainEvent.of("ProjectGrantChangedEvent", syncedProject, syncedProject,
                new com.source2deploy.event.project.ProjectGrantChangedEvent(
                        syncedProject, "primary", syncedRepo, "dev", syncedUser,
                        com.source2deploy.event.project.ProjectGrantChangedEvent.Action.GRANTED, 1L, Instant.now()));
        grantSync.receive(grantRev1);
        // Duplicate delivery of the exact same eventId is idempotent
        grantSync.receive(grantRev1);

        var created = data(mvc.perform(post(URL)
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, syncedUser)
                        .header("Idempotency-Key", "sync-ok-" + syncedProject)
                        .contentType("application/json")
                        .content(createBody))
                .andExpect(status().isAccepted()));
        UUID groupId = UUID.fromString(created.path("id").asText());
        read(groupId, syncedUser).andExpect(status().isOk());

        // Deliver REVOKED (revision 2) -> access is immediately revoked (403)
        var revokeRev2 = DomainEvent.of("ProjectGrantChangedEvent", syncedProject, syncedProject,
                new com.source2deploy.event.project.ProjectGrantChangedEvent(
                        syncedProject, "primary", syncedRepo, "dev", syncedUser,
                        com.source2deploy.event.project.ProjectGrantChangedEvent.Action.REVOKED, 2L, Instant.now()));
        grantSync.receive(revokeRev2);
        read(groupId, syncedUser).andExpect(status().isForbidden());

        // Late/out-of-order GRANTED (revision 1, new eventId) must be fenced as IGNORED_STALE and NOT resurrect access
        var staleGrantRev1 = DomainEvent.of("ProjectGrantChangedEvent", syncedProject, syncedProject,
                new com.source2deploy.event.project.ProjectGrantChangedEvent(
                        syncedProject, "primary", syncedRepo, "dev", syncedUser,
                        com.source2deploy.event.project.ProjectGrantChangedEvent.Action.GRANTED, 1L, Instant.now()));
        grantSync.receive(staleGrantRev1);
        assertEquals("IGNORED_STALE", db.queryForObject(
                "select outcome from deployment_inbox_events where consumer_name='project-grant-sync' and event_id=?",
                String.class, staleGrantRev1.eventId()));
        read(groupId, syncedUser).andExpect(status().isForbidden());

        // Newer GRANTED (revision 3) restores access cleanly
        var grantRev3 = DomainEvent.of("ProjectGrantChangedEvent", syncedProject, syncedProject,
                new com.source2deploy.event.project.ProjectGrantChangedEvent(
                        syncedProject, "primary", syncedRepo, "dev", syncedUser,
                        com.source2deploy.event.project.ProjectGrantChangedEvent.Action.GRANTED, 3L, Instant.now()));
        grantSync.receive(grantRev3);
        read(groupId, syncedUser).andExpect(status().isOk());

        // Unrelated project events and malformed payloads are safely ignored
        grantSync.receive(DomainEvent.of("ProjectCreatedEvent", syncedProject, syncedProject, Map.of("projectId", syncedProject)));
        grantSync.receive(DomainEvent.of("ProjectGrantChangedEvent", syncedProject, syncedProject, Map.of("invalid", true)));
    }

    @Test
    void enforcesSingleActiveRunPerProjectAcrossReleaseGroupsAndSingleDeploymentsAndEncryptsEnvVars() throws Exception {
        UUID isolatedProject = UUID.randomUUID();
        UUID secondProject = UUID.randomUUID();
        String user = "spam-guard-" + UUID.randomUUID();
        db.update("""
                INSERT INTO release_project_grants (project_id, environment, principal, repository_url)
                VALUES (?, 'dev', ?, ?), (?, 'dev', ?, ?)
                """, isolatedProject, user, REPO, secondProject, user, REPO);

        // 1. Concurrent POST /api/v1/release-groups with distinct Idempotency-Keys on the same project:
        //    exactly 1 succeeds (202), the other is rejected (409 PROJECT_RUN_IN_PROGRESS)
        String createGroupBody = """
                {"projectId":"%s","repositoryUrl":"%s","branch":"main","environment":"dev"}
                """.formatted(isolatedProject, REPO);
        var barrier = new java.util.concurrent.CyclicBarrier(2);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var f1 = pool.submit(() -> {
                barrier.await();
                return mvc.perform(post(URL)
                                .header(GatewayHop.KEY_HEADER, KEY)
                                .header(GatewayHop.SUBJECT_HEADER, user)
                                .header("Idempotency-Key", "concurrent-1-" + isolatedProject)
                                .contentType("application/json")
                                .content(createGroupBody))
                        .andReturn().getResponse().getStatus();
            });
            var f2 = pool.submit(() -> {
                barrier.await();
                return mvc.perform(post(URL)
                                .header(GatewayHop.KEY_HEADER, KEY)
                                .header(GatewayHop.SUBJECT_HEADER, user)
                                .header("Idempotency-Key", "concurrent-2-" + isolatedProject)
                                .contentType("application/json")
                                .content(createGroupBody))
                        .andReturn().getResponse().getStatus();
            });
            var statuses = new java.util.ArrayList<>(List.of(f1.get(), f2.get()));
            java.util.Collections.sort(statuses);
            assertEquals(List.of(202, 409), statuses);
        } finally {
            pool.shutdownNow();
        }

        UUID activeGroupId = db.queryForObject(
                "SELECT id FROM release_groups WHERE project_id = ?", UUID.class, isolatedProject);
        assertNotNull(activeGroupId);

        // 2. While the release group is active, creating a single-app deployment on the same project is also rejected (409)
        String singleBody = """
                {"projectId":"%s","repositoryUrl":"%s","branch":"main","environment":"dev",
                 "environmentVariables":{"DB_SECRET":"top-secret-value-999"}}
                """.formatted(isolatedProject, REPO);
        mvc.perform(post("/api/v1/deployments")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, user)
                        .header("Accept-Language", "vi")
                        .header("Idempotency-Key", "cross-single-" + isolatedProject)
                        .contentType("application/json")
                        .content(singleBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DEPLOYMENT_ALREADY_IN_PROGRESS"));

        // 3. Another project can still run in parallel without being blocked
        mvc.perform(post(URL)
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, user)
                        .header("Idempotency-Key", "other-proj-" + secondProject)
                        .contentType("application/json")
                        .content("""
                                {"projectId":"%s","repositoryUrl":"%s","branch":"main","environment":"dev"}
                                """.formatted(secondProject, REPO)))
                .andExpect(status().isAccepted());

        // 4. After cancelling the active release group, creating a single-app deployment on isolatedProject succeeds
        mvc.perform(post(URL + "/" + activeGroupId + "/cancel")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, user)
                        .header("Idempotency-Key", "cancel-active-" + activeGroupId))
                .andExpect(status().isAccepted());

        String depResp = mvc.perform(post("/api/v1/deployments")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, user)
                        .header("Idempotency-Key", "single-after-cancel-" + isolatedProject)
                        .contentType("application/json")
                        .content(singleBody))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID depId = UUID.fromString(json.readTree(depResp).at("/data/id").asText());

        // 5. While single-app deployment is active, creating a release group on the same project is rejected (409)
        mvc.perform(post(URL)
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, user)
                        .header("Idempotency-Key", "cross-group-" + isolatedProject)
                        .contentType("application/json")
                        .content(createGroupBody))
                .andExpect(status().isConflict());

        // 6. Verify #17: deployment_env_vars stores AES-256-GCM ciphertext, never plaintext
        String storedEncrypted = db.queryForObject(
                "SELECT encrypted_value FROM deployment_env_vars WHERE deployment_id = ? AND var_key = 'DB_SECRET'",
                String.class, depId);
        String storedAlg = db.queryForObject(
                "SELECT encryption_alg FROM deployment_env_vars WHERE deployment_id = ? AND var_key = 'DB_SECRET'",
                String.class, depId);
        assertNotNull(storedEncrypted);
        assertTrue(storedEncrypted.startsWith("v1:"));
        assertFalse(storedEncrypted.contains("top-secret-value-999"));
        assertEquals("AES-256-GCM", storedAlg);
        assertEquals("top-secret-value-999", envVars.decryptValue(depId, "DB_SECRET").orElseThrow());
    }

    private <T> T outboxPayload(UUID deploymentId, String eventType, Class<T> type) throws Exception {
        String raw = db.queryForObject("""
                select payload from deployment_outbox_events
                where deployment_id=? and event_type=? order by created_at desc limit 1
                """, String.class, deploymentId, eventType);
        return json.treeToValue(json.readTree(raw).required("payload"), type);
    }
}
