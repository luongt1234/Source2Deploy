package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent.Workload;
import com.source2deploy.event.manifest.GroupInfrastructureResultEvent;
import com.source2deploy.event.manifest.ServiceDefinition.Visibility;
import com.source2deploy.event.manifest.GroupRolloutEvent;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Testcontainers(disabledWithoutDocker = true)
class SandboxWorkerTest {
    @Container
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");
    final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    final UUID project = UUID.randomUUID();
    final String registry = "localhost:5000/source2deploy";
    final UUID version = UUID.randomUUID();
    final String image = registry + "/" + project + "/api@sha256:" + "1".repeat(64);
    final Workload api = new Workload(8080, Visibility.PUBLIC, null,
            Map.of("TOKEN", "s2d-secret://" + version + "/TOKEN"));
    final SandboxRuntime runtime = mock(SandboxRuntime.class);
    final KafkaTemplate<String, Object> kafka = mock(KafkaTemplate.class);
    JdbcTemplate db;
    TransactionTemplate tx;
    SandboxWorker worker;

    @BeforeEach
    void setup() {
        var ds = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
        Flyway.configure().dataSource(ds).load().migrate();
        db = new JdbcTemplate(ds);
        tx = new TransactionTemplate(new DataSourceTransactionManager(ds));
        db.update("truncate sandbox_services,sandbox_commands,sandbox_nodes cascade");
        db.update("insert into sandbox_nodes values ('engine-a',true,8192,8000)");
        db.update("insert into sandbox_cluster_members values (?,'test','engine-a')",project);
        db.update("insert into sandbox_services values (?,'test','api',8080,true,10001,128,250,true,'app',2)", project);
        db.update("insert into sandbox_image_reviews values (?,'test','api',?,true,true,true,true,now()+interval '10 days')", project, image);
        db.update("insert into sandbox_migrations values (?,'test','api','app',2,'owner',true,'APPLIED')", project);
        db.update("insert into sandbox_secret_versions values (?,?,'test','api','TOKEN',true)", version, project);
        worker = worker(runtime);
    }

    static SandboxCluster cluster(JdbcTemplate db, String node) {
        var cli = mock(DockerCli.class);
        when(cli.run("info","--format","{{.ID}}")).thenReturn(node);
        return new SandboxCluster(db,cli);
    }

    @Test
    void onlyMemberCanStageAndOnlyPinnedEngineCanRetireDuringDrain() {
        var cmd = request();
        submit(cmd);
        worker = new SandboxWorker(db,json,new SandboxPolicy(db,registry),runtime,kafka,
                mock(SandboxDatabases.class),mock(SandboxImages.class),cluster(db,"engine-b"));
        tick();
        assertEquals("PENDING",status(cmd));
        var other = worker;
        worker = worker(runtime);
        tick();
        assertEquals("STAGING",status(cmd));
        assertEquals("engine-a",db.queryForObject("select engine_id from sandbox_commands", String.class));
        db.update("update sandbox_nodes set accepting=false");
        db.update("update sandbox_commands set status='RETIRING',next_attempt=now()");
        worker = other;
        tick();
        assertEquals("RETIRING",status(cmd));
        worker = worker(runtime);
        tick();
        assertEquals("RETIRED",status(cmd));
        verify(runtime).retire(cmd);
        var next = request();
        submit(next);
        tick();
        assertEquals("CLUSTER_DENIED",stateCode(next));
    }

    String stateCode(GroupInfrastructureRequestedEvent cmd) {
        return db.queryForObject("select result#>>'{payload,errorCode}' from sandbox_commands where command_id=?",
                String.class,cmd.commandId());
    }

    @Test
    void fullNodeHandsOffBeforeAnySideEffects() {
        db.update("update sandbox_nodes set memory_mb=64");
        db.update("insert into sandbox_nodes values ('engine-b',true,8192,8000)");
        db.update("insert into sandbox_cluster_members values (?,'test','engine-b')",project);
        var cmd = request();
        submit(cmd);
        tick();
        assertEquals("PENDING",status(cmd));
        assertEquals("engine-b",db.queryForObject("select engine_id from sandbox_commands",String.class));
        verifyNoInteractions(runtime);
        worker = new SandboxWorker(db,json,new SandboxPolicy(db,registry),runtime,kafka,
                mock(SandboxDatabases.class),mock(SandboxImages.class),cluster(db,"engine-b"));
        tick();
        assertEquals("STAGING",status(cmd));
        db.update("delete from sandbox_cluster_members where engine_id='engine-b'");
        tick();
        assertEquals("CLUSTER_DENIED",stateCode(cmd));
        verify(runtime,never()).prepare(any(),any());
    }

    @Test
    void cancellationBeforePlacementDoesNotRequireAnEngine() {
        var cmd = request();
        submit(cmd);
        db.update("update sandbox_commands set status='RETIRING'");
        tick();
        assertEquals("RETIRED",status(cmd));
        verifyNoInteractions(runtime);
    }

    @Test
    void noScopeOrInsufficientCapacityBlocksProvisioning() {
        db.update("delete from sandbox_cluster_members");
        denied("CLUSTER_DENIED");
        db.update("insert into sandbox_cluster_members values (?,'test','engine-a')",project);
        db.update("update sandbox_nodes set memory_mb=64");
        denied("CLUSTER_CAPACITY");
    }

    SandboxWorker worker(SandboxRuntime docker) {
        return new SandboxWorker(db, json, new SandboxPolicy(db, registry), docker, kafka, mock(SandboxDatabases.class), mock(SandboxImages.class), SandboxWorkerTest.cluster(db,"engine-a"));
    }

    GroupInfrastructureRequestedEvent request() {
        return new GroupInfrastructureRequestedEvent(UUID.randomUUID(), UUID.randomUUID(), 1, project, "test",
                Map.of("api", image), Map.of("api", api));
    }

    void submit(GroupInfrastructureRequestedEvent cmd) {
        tx.executeWithoutResult(t -> worker.receive(new DomainEvent<>(cmd.commandId(), "GroupInfrastructureRequestedEvent",
                UUID.randomUUID(), cmd.releaseGroupId(), Instant.now(), 1, json.convertValue(cmd, Map.class))));
    }

    void tick() {
        tx.executeWithoutResult(t -> {
            try { worker.reconcile(); } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    String status(GroupInfrastructureRequestedEvent cmd) {
        return db.queryForObject("select status from sandbox_commands where command_id=?", String.class, cmd.commandId());
    }

    void denied(String expected) {
        var cmd = request();
        submit(cmd);
        tick();
        assertEquals("REJECTED", status(cmd));
        assertEquals(expected, db.queryForObject("select result#>>'{payload,errorCode}' from sandbox_commands where command_id=?",
                String.class, cmd.commandId()));
        verifyNoInteractions(runtime);
    }

    @Test
    void legacyCommandsHaveNoPublicDefaultsAndWrongCorrelationIsIgnored() {
        var cmd = new GroupInfrastructureRequestedEvent(UUID.randomUUID(), UUID.randomUUID(), 1,
                project, "test", Map.of("api", image));
        worker.receive(new DomainEvent<>(cmd.commandId(), "GroupInfrastructureRequestedEvent",
                project, UUID.randomUUID(), Instant.now(), 1, cmd));
        assertEquals(0, db.queryForObject("select count(*) from sandbox_commands", Integer.class));
        submit(cmd);
        tick();
        assertEquals("REJECTED", status(cmd));
        assertEquals("MISSING_WORKLOADS", db.queryForObject(
                "select result#>>'{payload,errorCode}' from sandbox_commands", String.class));
        verifyNoInteractions(runtime);
        assertNull(SandboxIngress.config(Map.of("worker",new Workload(8080,Visibility.INTERNAL,null,Map.of()))));
        assertThrows(IllegalArgumentException.class, () -> new GroupInfrastructureRequestedEvent(UUID.randomUUID(),
                UUID.randomUUID(), 1, project,"test", Map.of("api",image), Map.of("other",api)));
    }

    @Test
    void invalidHealthPathAndNamespaceFailClosed() {
        var policy = new SandboxPolicy(db, registry);
        var invalid = new Workload(8080, Visibility.PUBLIC,
                new com.source2deploy.event.manifest.ServiceDefinition.Readiness("/bad path", 1), Map.of());
        var cmd = new GroupInfrastructureRequestedEvent(UUID.randomUUID(), UUID.randomUUID(), 1, project,
                "test", Map.of("api", image), Map.of("api",invalid));
        assertEquals("INVALID_WORKLOAD", assertThrows(SandboxPolicy.Denied.class, () -> policy.authorize(cmd)).getMessage());
        var crossProject = new GroupInfrastructureRequestedEvent(UUID.randomUUID(), UUID.randomUUID(), 1,
                UUID.randomUUID(), "test", Map.of("api", image), Map.of("api", api));
        assertEquals("REGISTRY_DENIED", assertThrows(SandboxPolicy.Denied.class, () -> policy.authorize(crossProject)).getMessage());
    }

    @Test
    void legacyReviewFlagsCannotBypassSignedEvidenceOrStartMigrations() {
        var databases = mock(SandboxDatabases.class);
        worker = new SandboxWorker(db,json,new SandboxPolicy(db,registry),runtime,kafka,databases,
                new SandboxImages(db,json,registry,"http","",""), cluster(db,"engine-a"));
        denied("IMAGE_REJECTED");
        verifyNoInteractions(databases);
        assertEquals(0,db.queryForObject("select count(*) from sandbox_image_holds",Integer.class));
    }

    @Test
    void gatesRejectBeforeDocker() {
        db.update("update sandbox_services set registry_read=false");
        denied("REGISTRY_DENIED");
        db.update("update sandbox_services set registry_read=true");
        db.update("update sandbox_migrations set status='FAILED'");
        denied("MIGRATION_BLOCKED");
        db.update("update sandbox_migrations set status='APPLIED',backwards_compatible=false");
        denied("MIGRATION_BLOCKED");
        db.update("update sandbox_migrations set backwards_compatible=true");
        for (var flag : new String[]{"scan_passed","signature_verified","provenance_verified","sbom_verified"}) {
            db.update("update sandbox_image_reviews set " + flag + "=false");
            denied("IMAGE_REJECTED");
            db.update("update sandbox_image_reviews set " + flag + "=true");
        }
        db.update("update sandbox_image_reviews set retain_until=now()");
        denied("IMAGE_REJECTED");
        db.update("update sandbox_image_reviews set retain_until=now()+interval '10 days'");
        db.update("insert into sandbox_services values (?,'prod','api',8080,true,10001,128,250,true,null,null)", project);
        db.update("update sandbox_secret_versions set environment='prod'");
        denied("SECRET_DENIED");
        db.update("update sandbox_services set allow_public=false");
        denied("SERVICE_DENIED");
    }

    @Test
    void rolloutFencesWrongDigestEngineReplayAndFailedRetirement() throws Exception {
        var cmd = new GroupInfrastructureRequestedEvent(UUID.randomUUID(),UUID.randomUUID(),1,project,"test",
                Map.of("api",image),Map.of("api",new Workload(8080,Visibility.PUBLIC,null,api.configRefs(),null,Map.of())));
        var group = cmd.releaseGroupId();
        when(runtime.prepare(eq(cmd),any())).thenReturn(new GroupInfrastructureResultEvent(
                cmd.commandId(),group,1,project,"test","private",2345,Map.of("api","api"),null,
                GroupInfrastructureResultEvent.targetsFor(cmd)));
        submit(cmd);
        tick();
        tick();
        assertEquals("PREPARED",status(cmd));
        var cli = mock(DockerCli.class);
        var sandbox = mock(DockerSandbox.class);
        var rollout = new SandboxRollout(db,json,cli,sandbox,new SandboxPolicy(db,registry),worker,kafka);
        for (var digest : List.of(image.replace("sha256:", "sha256:0"),image)) {
            var apiState = new GroupRolloutEvent.Service(digest,GroupRolloutEvent.Status.STARTING,
                    GroupRolloutEvent.Health.UNKNOWN,Instant.now().plusSeconds(60));
            var action = new GroupRolloutEvent(cmd.commandId(),group,project,"test",1,1,
                    GroupRolloutEvent.Phase.STARTING,List.of("api"),"api",Map.of("api",apiState),null);
            rollout.receive(DomainEvent.of("GroupRolloutEvent",group,group,action));
            assertEquals(digest.equals(image) ? 1 : 0,db.queryForObject(
                    "select rollout_revision from sandbox_commands",Integer.class));
        }
        when(cli.run("info","--format","{{.ID}}")).thenReturn("engine-b","engine-a");
        rollout.execute();
        verify(cli,never()).inspect(any(),any());
        submit(cmd);
        assertNull(db.queryForObject("select next_attempt from sandbox_commands",String.class));
        var rollback = new GroupRolloutEvent(cmd.commandId(),group,project,"test",1,2,
                GroupRolloutEvent.Phase.ROLLING_BACK,List.of("api"),null,Map.of("api",
                new GroupRolloutEvent.Service(image,GroupRolloutEvent.Status.FAILED,
                        GroupRolloutEvent.Health.UNHEALTHY,null)),GroupRolloutEvent.Failure.UNHEALTHY);
        doThrow(new SandboxUnavailable()).when(sandbox).retire(cmd,List.of("api"));
        for (int i=0;i<2;i++) {
            rollout.receive(DomainEvent.of("GroupRolloutEvent",group,group,rollback));
            rollout.execute();
        }
        verify(sandbox,times(1)).retire(cmd,List.of("api"));
        assertEquals("ERROR",db.queryForObject("select runtime_result->'payload'->>'outcome' from sandbox_commands",
                String.class));
        assertEquals("PREPARED",status(cmd));
    }

    @Test
    void removesInReverseOrderAndPreservesForeignWorkload() {
        var cmd = new GroupInfrastructureRequestedEvent(UUID.randomUUID(),UUID.randomUUID(),1,project,"test",
                Map.of("api",image,"job",image,"other",image),Map.of("api",api,"job",api,"other",api));
        var cli = mock(DockerCli.class);
        var sandbox = new DockerSandbox(cli,mock(RuntimeSecrets.class),mock(RuntimeDatabase.class));
        String scope = DockerSandbox.scope(cmd);
        for (var key : List.of("api","job","other")) {
            var container = json.createObjectNode().put("Id",key);
            container.putObject("Config").putObject("Labels").put("s2d.scope",scope)
                    .put("s2d.command",key.equals("other") ? "foreign" : cmd.commandId().toString());
            when(cli.inspect("container",scope+"-"+key)).thenReturn(container,key.equals("other") ? container : null);
        }
        assertThrows(SandboxUnavailable.class,() -> sandbox.retire(cmd,List.of("job","api","other")));
        var ordered = inOrder(cli);
        ordered.verify(cli).run("rm","-f","api");
        ordered.verify(cli).run("rm","-f","job");
        verify(cli,never()).run("rm","-f","other");
    }

    @Test
    void duplicateConflictRetryRestartAndPublish() throws Exception {
        var cmd = request();
        var result = new GroupInfrastructureResultEvent(cmd.commandId(), cmd.releaseGroupId(), 1, project, "test",
                "private", 2345, Map.of("api","api"), null);
        when(runtime.prepare(eq(cmd), any())).thenThrow(new SandboxUnavailable()).thenReturn(result);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> submit(cmd));
            var second = pool.submit(() -> submit(cmd));
            first.get();
            second.get();
        }
        assertEquals(1, db.queryForObject("select count(*) from sandbox_commands", Integer.class));
        submit(new GroupInfrastructureRequestedEvent(cmd.commandId(), cmd.releaseGroupId(), 1, project, "test",
                Map.of("api",image), Map.of("api",new Workload(9090, Visibility.PUBLIC,null,Map.of()))));
        tick();
        assertEquals("STAGING", status(cmd));
        tick();
        assertEquals("STAGING", status(cmd));
        worker = worker(runtime);
        db.update("update sandbox_commands set next_attempt=now()");
        tick();
        assertEquals("PREPARED", status(cmd));
        when(kafka.send(anyString(), anyString(), any())).thenReturn(CompletableFuture.failedFuture(new Exception()),
                CompletableFuture.completedFuture(null));
        assertThrows(java.util.concurrent.ExecutionException.class, worker::publish);
        worker.publish();
        submit(cmd);
        tick();
        worker.publish();
        verify(runtime, times(3)).prepare(eq(cmd), any());
        verify(kafka, times(2)).send(eq("group.infrastructure.results"), eq(cmd.releaseGroupId().toString()), any());
        var another = request();
        submit(another);
        assertEquals("REJECTED", status(another));
        db.update("update sandbox_commands set status='RETIRING',next_attempt=now() where command_id=?", cmd.commandId());
        tick();
        verify(runtime).retire(cmd);
        submit(cmd);
        assertEquals("RETIRED", status(cmd));
    }

    private GroupInfrastructureRequestedEvent candidate(String path) {
        return new GroupInfrastructureRequestedEvent(UUID.randomUUID(),UUID.randomUUID(),1,project,"test",
                Map.of("api",image),Map.of("api",new Workload(8080,Visibility.PUBLIC,
                new com.source2deploy.event.manifest.ServiceDefinition.Readiness(path,30),
                api.configRefs(),null,Map.of())));
    }

    private GroupInfrastructureRequestedEvent stable() {
        var first = candidate("/");
        submit(first);
        db.update("""
                update sandbox_commands set status='PREPARED',engine_id='engine-a',stable=true,
                next_attempt=null,rollout_revision=2,result='{"payload":{"loopbackPort":1234}}'
                where command_id=?
                """,first.commandId());
        return first;
    }

    @Test void upgradePinsEngineAndSlotAndRejectsConflictingOrIncompatibleRelease() {
        var first = stable();
        var invalid = candidate("/different");
        submit(invalid);
        tick();
        assertEquals("INCOMPATIBLE_INGRESS",stateCode(invalid));
        db.update("update sandbox_nodes set accepting=false");
        var draining = candidate("/");
        submit(draining);
        tick();
        assertEquals("CLUSTER_DENIED",stateCode(draining));
        db.update("update sandbox_nodes set accepting=true");
        var cmd = candidate("/");
        submit(cmd);
        var second = candidate("/");
        submit(second);
        assertEquals("ENVIRONMENT_BUSY",stateCode(second));
        var original = worker;
        worker = new SandboxWorker(db,json,new SandboxPolicy(db,registry),runtime,kafka,
                mock(SandboxDatabases.class),mock(SandboxImages.class),cluster(db,"engine-b"));
        tick();
        assertEquals("PENDING",status(cmd));
        worker = original;
        tick();
        assertEquals("STAGING",status(cmd));
        var previous = new GroupInfrastructureResultEvent.Stable(first.commandId(),first.releaseGroupId(),first.images());
        String network = DockerSandbox.network(cmd,true);
        var result = new GroupInfrastructureResultEvent(cmd.commandId(),cmd.releaseGroupId(),1,project,"test",
                network,1234,Map.of("api",network+"-api"),null,GroupInfrastructureResultEvent.targetsFor(cmd),previous);
        when(runtime.prepareUpgrade(eq(cmd),any(),eq(network),eq(previous),eq(1234))).thenReturn(result);
        tick();
        verify(runtime).prepareUpgrade(eq(cmd),any(),eq(network),eq(previous),eq(1234));
        assertEquals("PREPARED",status(cmd));
        assertEquals("PREPARED",status(first));
        verify(runtime,never()).retire(first);
    }

    @Test void missingStableWorkloadCannotAcknowledgeRestoreOrPromoteWrongRelease() throws Exception {
        var first = stable();
        var next = candidate("/");
        submit(next);
        db.update("update sandbox_commands set status='PREPARED',next_attempt=null where command_id=?",next.commandId());
        var cli = mock(DockerCli.class);
        when(cli.run("info","--format","{{.ID}}")).thenReturn("engine-a");
        var sandbox = new DockerSandbox(cli,mock(RuntimeSecrets.class),mock(RuntimeDatabase.class));
        var rollout = new SandboxRollout(db,json,cli,sandbox,new SandboxPolicy(db,registry),worker,kafka);
        var group = next.releaseGroupId();
        for (var id : List.of(UUID.randomUUID(),first.commandId())) {
            var previous = new GroupInfrastructureResultEvent.Stable(id,first.releaseGroupId(),first.images());
            var action = new GroupRolloutEvent(next.commandId(),group,project,"test",1,2,
                    GroupRolloutEvent.Phase.ROLLING_BACK,List.of("api"),null,Map.of("api",
                    new GroupRolloutEvent.Service(image,GroupRolloutEvent.Status.FAILED,
                            GroupRolloutEvent.Health.UNHEALTHY,null)),GroupRolloutEvent.Failure.UNHEALTHY,previous);
            rollout.receive(DomainEvent.of("GroupRolloutEvent",group,group,action));
            assertEquals(id.equals(first.commandId()) ? 2 : 0,db.queryForObject(
                    "select rollout_revision from sandbox_commands where command_id=?",Integer.class,next.commandId()));
        }
        rollout.execute();
        assertEquals("ERROR",db.queryForObject("""
                select runtime_result->'payload'->>'outcome' from sandbox_commands where command_id=?
                """,String.class,next.commandId()));
        verify(cli).inspect("container",DockerSandbox.scope(first)+"-api");
        verify(cli,never()).run(eq("rm"),anyString(),anyString());
        assertEquals(first.commandId(),db.queryForObject("select command_id from sandbox_commands where stable",UUID.class));
    }

    @Test void unavailableNodeMustNotSwitchAfterTheDeadline() throws Exception {
        var first = stable();
        var next = candidate("/");
        submit(next);
        db.update("update sandbox_commands set status='PREPARED',next_attempt=null where command_id=?",next.commandId());
        var cli = mock(DockerCli.class);
        var runtime = mock(DockerSandbox.class);
        when(cli.run("info","--format","{{.ID}}")).thenReturn("engine-b","engine-a");
        var rollout = new SandboxRollout(db,json,cli,runtime,new SandboxPolicy(db,registry),worker,kafka);
        var group = next.releaseGroupId();
        var previous = new GroupInfrastructureResultEvent.Stable(first.commandId(),first.releaseGroupId(),first.images());
        var action = new GroupRolloutEvent(next.commandId(),group,project,"test",1,1,
                GroupRolloutEvent.Phase.SWITCHING,List.of("api"),null,Map.of("api",
                new GroupRolloutEvent.Service(image,GroupRolloutEvent.Status.READY,
                        GroupRolloutEvent.Health.HEALTHY,null)),null,previous);
        rollout.receive(DomainEvent.of("GroupRolloutEvent",group,group,action));
        rollout.execute();
        assertNull(db.queryForObject("select runtime_result from sandbox_commands where command_id=?",
                String.class,next.commandId()));
        db.update("update sandbox_commands set switch_deadline=now()-interval '1 second' where command_id=?",
                next.commandId());
        rollout.execute();
        assertEquals("ERROR",db.queryForObject("""
                select runtime_result#>>'{payload,outcome}' from sandbox_commands where command_id=?
                """,String.class,next.commandId()));
        verifyNoInteractions(runtime);
        verify(cli,never()).inspect(any(),any());
        assertEquals(first.commandId(),db.queryForObject("select command_id from sandbox_commands where stable",UUID.class));
    }

    @Test void samplingFencesEngineAndContainerAndRetriesTheSameWindow() throws Exception {
        var cmd = stable();
        var cli = mock(DockerCli.class);
        when(cli.run("info","--format","{{.ID}}")).thenReturn("engine-b","engine-a");
        var telemetry = new DockerTelemetry(cli,json);
        var sampler = new SandboxSampling(db,tx,json,cli,telemetry,kafka,15);
        sampler.register();
        sampler.register();
        tx.executeWithoutResult(status -> sampler.sample());
        verify(cli,never()).inspect(any(),any());
        var foreign = json.createObjectNode().put("Id","1".repeat(64));
        foreign.putObject("Config").putObject("Labels").put("s2d.command","foreign");
        when(cli.inspect("container",DockerSandbox.scope(cmd)+"-api")).thenReturn(foreign);
        tx.executeWithoutResult(status -> sampler.sample());
        verify(cli,times(2)).run("info","--format","{{.ID}}");
        verify(cli,times(2)).inspect(eq("container"),anyString());
        verifyNoMoreInteractions(cli);
        var pending = json.readTree(db.queryForObject("select pending from sandbox_sampling",String.class));
        assertEquals("UNAVAILABLE",pending.at("/payload/services/api/state").asText());
        assertTrue(pending.at("/payload/services/api/partial").asBoolean());
        assertFalse(pending.toString().contains("foreign"));
        when(kafka.send(anyString(),anyString(),any())).thenReturn(
                CompletableFuture.failedFuture(new Exception()),CompletableFuture.completedFuture(null));
        assertThrows(SandboxUnavailable.class,() -> tx.executeWithoutResult(status -> sampler.publish()));
        var restarted = new SandboxSampling(db,tx,json,cli,telemetry,kafka,15);
        tx.executeWithoutResult(status -> restarted.publish());
        assertNull(db.queryForObject("select pending from sandbox_sampling",String.class));
        var sent = org.mockito.ArgumentCaptor.forClass(DomainEvent.class);
        verify(kafka,times(2)).send(eq("group.runtime.samples"),eq(cmd.releaseGroupId().toString()),sent.capture());
        assertEquals(sent.getAllValues().getFirst(),sent.getAllValues().getLast());
        db.update("update sandbox_commands set status='RETIRED'");
        db.update("update sandbox_sampling set due_at=now()");
        tx.executeWithoutResult(status -> restarted.sample());
        assertNull(db.queryForObject("select pending from sandbox_sampling",String.class));
    }

    @Test void recoveryOfLostCleanupAckDoesNotTouchAReplacementContainer() throws Exception {
        var cmd = candidate("/");
        submit(cmd);
        db.update("update sandbox_commands set status='PREPARED',engine_id='engine-a',next_attempt=null");
        var cli = mock(DockerCli.class);
        when(cli.run("info","--format","{{.ID}}")).thenReturn("engine-a");
        var sandbox = mock(DockerSandbox.class);
        var rollout = new SandboxRollout(db,json,cli,sandbox,new SandboxPolicy(db,registry),worker,kafka);
        var group = cmd.releaseGroupId();
        var state = new GroupRolloutEvent.Service(image,GroupRolloutEvent.Status.STARTING,
                GroupRolloutEvent.Health.UNKNOWN,Instant.now().plusSeconds(20));
        for (long revision : List.of(2L,4L,4L,6L)) {
            var action = new GroupRolloutEvent(cmd.commandId(),group,project,"test",1,revision,
                    GroupRolloutEvent.Phase.ROLLING_BACK,List.of("api"),null,Map.of("api",state),
                    revision==6 ? GroupRolloutEvent.Failure.RUNTIME_ERROR : GroupRolloutEvent.Failure.CANCELLED);
            rollout.receive(DomainEvent.of("GroupRolloutEvent",group,group,action));
            rollout.execute();
            assertEquals("RETIRED",status(cmd));
            if (revision==2) {
                db.update("update sandbox_commands set runtime_published_at=now()");
                var replacement = candidate("/");
                submit(replacement);
                assertEquals("PENDING",status(replacement));
            }
        }
        verify(sandbox,times(1)).retire(cmd,List.of("api"));
        verifyNoMoreInteractions(sandbox);
        var result = json.readTree(db.queryForObject("""
                select runtime_result from sandbox_commands where command_id=? and runtime_published_at is null
                """,String.class,cmd.commandId()));
        assertEquals(4,result.at("/payload/revision").asLong());
        assertEquals("REMOVED",result.at("/payload/outcome").asText());
    }
}
