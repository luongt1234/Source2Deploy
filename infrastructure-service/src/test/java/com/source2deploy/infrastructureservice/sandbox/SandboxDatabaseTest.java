package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent.Workload;
import com.source2deploy.event.manifest.ServiceDefinition.Visibility;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@Testcontainers(disabledWithoutDocker = true)
class SandboxDatabaseTest {
    @Container
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");
    static final String CREATE = """
            [{"op":"CREATE_TABLE","table":"orders","columns":{"note":"TEXT"}}]
            """;
    static final String EXPAND = """
            [{"op":"ADD_COLUMN","table":"orders","columns":{"active":"BOOLEAN"}}]
            """;
    final UUID project = UUID.randomUUID();
    final String suffix = project.toString().substring(0, 8);
    final String database = "orders_" + suffix;
    final String owner = "owner_" + suffix;
    final String runtime = "runtime_" + suffix;
    final String registry = "localhost:5000/source2deploy";
    final String image = registry + "/" + project + "/api@sha256:" + "a".repeat(64);
    final SandboxRuntime docker = mock(SandboxRuntime.class);
    @TempDir Path dir;
    JdbcTemplate db;
    JdbcTemplate target;
    JdbcTemplate app;
    TransactionTemplate tx;
    SandboxWorker worker;
    SandboxDatabaseTargets targets;

    @BeforeEach
    void setup() throws Exception {
        var data = new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
        Flyway.configure().dataSource(data).load().migrate();
        db = new JdbcTemplate(data);
        tx = new TransactionTemplate(new DataSourceTransactionManager(data));
        db.execute("truncate sandbox_services,sandbox_commands,sandbox_nodes cascade");
        db.update("insert into sandbox_nodes values ('engine-a',true,8192,8000)");
        db.update("insert into sandbox_cluster_members values (?,'test','engine-a')",project);
        db.execute("create role " + owner + " login password 'fixture'");
        db.execute("create role " + runtime + " login password 'fixture'");
        db.execute("create database " + database + " owner " + owner);
        db.execute("revoke all on database " + database + " from public");
        var url = "jdbc:postgresql://" + pg.getHost() + ":" + pg.getFirstMappedPort() + "/" + database;
        target = new JdbcTemplate(new DriverManagerDataSource(url, owner, "fixture"));
        app = new JdbcTemplate(new DriverManagerDataSource(url, runtime, "fixture"));
        var password = Files.writeString(dir.resolve("owner.txt"), "fixture\n");
        targets = new SandboxDatabaseTargets(List.of(new SandboxDatabaseTargets.Target(project, "test", "api",
                database, pg.getHost(), pg.getFirstMappedPort(), owner, password, runtime, null)));
        db.update("insert into sandbox_services values (?,'test','api',8080,false,10001,128,250,true,?,1)", project, database);
        db.update("insert into sandbox_image_reviews values (?,'test','api',?,true,true,true,true,now()+interval '9 days')",
                project, image);
        plan(1, CREATE);
        worker = newWorker();
    }

    SandboxWorker newWorker() {
        var mapper = new ObjectMapper().findAndRegisterModules();
        return new SandboxWorker(db, mapper, new SandboxPolicy(db, registry), docker, mock(KafkaTemplate.class),
                new SandboxDatabases(db, mapper, targets), mock(SandboxImages.class), SandboxWorkerTest.cluster(db,"engine-a"));
    }

    void plan(int version, String changes) {
        db.update("""
                insert into sandbox_migrations(project_id, environment, service_key, database_name, schema_version,
                    backwards_compatible, status, plan, runtime_role, access_mode)
                values (?,'test','api',?,?,true,'PENDING',?::jsonb,?,'READ_WRITE')
                """, project, database, version, changes, runtime);
        db.update("update sandbox_services set schema_version=?", version);
        approve(version);
    }

    void approve(int version) {
        db.update("""
                update sandbox_migrations m set approved_by='operator', approved_digest=sandbox_migration_digest(m),
                  status='PENDING' where schema_version=?
                """, version);
    }

    UUID submit() {
        var cmd = new GroupInfrastructureRequestedEvent(UUID.randomUUID(), UUID.randomUUID(), 1, project, "test",
                Map.of("api",image), Map.of("api",new Workload(8080,Visibility.INTERNAL,null,Map.of())));
        tx.executeWithoutResult(t -> worker.receive(new DomainEvent<>(cmd.commandId(), "GroupInfrastructureRequestedEvent",
                project, cmd.releaseGroupId(), Instant.now(), 1, cmd)));
        return cmd.commandId();
    }

    void tick(boolean rollback) {
        tx.executeWithoutResult(t -> {
            try { worker.reconcile(); } catch (Exception e) { throw new RuntimeException(e); }
            if (rollback) t.setRollbackOnly();
        });
    }

    String state(UUID id) {
        return db.queryForObject("select coalesce(result#>>'{payload,errorCode}', status) from sandbox_commands where command_id=?",
                String.class, id);
    }

    void retire(UUID id) {
        db.update("update sandbox_commands set status='RETIRING', next_attempt=now() where command_id=?", id);
        tick(false);
        assertEquals("RETIRED", state(id));
    }

    @Test
    void runtimeCanWriteButCannotChangeSchemaOrLedgerAndOldRowsSurviveExpansion() {
        var id = submit();
        tick(false);
        assertEquals("STAGING", state(id));
        app.update("insert into s2d_app.orders(note) values ('existing')");
        assertThrows(org.springframework.dao.DataAccessException.class, () -> app.execute("alter table s2d_app.orders add bad int"));
        assertThrows(org.springframework.dao.DataAccessException.class, () -> app.execute("delete from s2d_meta.history"));
        assertThrows(org.springframework.dao.DataAccessException.class, () -> app.execute("delete from s2d_app.orders"));
        retire(id);
        plan(2, EXPAND);
        db.update("update sandbox_migrations set access_mode='READ_ONLY' where schema_version=2");
        approve(2);
        id = submit();
        tick(false);
        assertEquals("STAGING", state(id));
        assertEquals("existing", app.queryForObject("select note from s2d_app.orders where active is null", String.class));
        assertThrows(org.springframework.dao.DataAccessException.class, () -> app.update("insert into s2d_app.orders(note) values ('no')"));
        assertEquals(2, target.queryForObject("select count(*) from s2d_meta.history", Integer.class));
    }

    @Test
    void recoversAfterTargetCommitWithoutReexecutingDdl() {
        var id = submit();
        tick(true);
        assertEquals("PENDING",state(id));
        app.update("insert into s2d_app.orders(note) values ('once')");
        worker = newWorker();
        tick(false);
        assertEquals("STAGING",state(id));
        assertEquals("APPLIED",db.queryForObject("select status from sandbox_migrations", String.class));
        assertEquals(1, target.queryForObject("select count(*) from s2d_meta.history",Integer.class));
        assertEquals("once", app.queryForObject("select note from s2d_app.orders",String.class));
    }

    @Test
    void badOperationRollsBackWholeBatchAndRequiresExplicitRetry() {
        plan(2, EXPAND.replace("orders","missing"));
        var id = submit();
        tick(false);
        assertEquals("MIGRATION_FAILED", state(id));
        assertNull(target.queryForObject("select to_regclass('s2d_app.orders')", String.class));
        assertEquals("FAILED",db.queryForObject("select status from sandbox_migrations where schema_version=2",String.class));
        var blocked = submit();
        tick(false);
        assertEquals("MIGRATION_BLOCKED",state(blocked));
        db.update("update sandbox_migrations set plan=?::jsonb where schema_version=2", EXPAND);
        approve(2);
        worker = newWorker();
        var fresh = submit();
        tick(false);
        assertEquals("STAGING", state(fresh));
        assertEquals(2,target.queryForObject("select count(*) from s2d_meta.history",Integer.class));
        verify(docker,never()).prepare(any(),any());
    }

    @Test
    void lockedDatabaseIsDeferredThenResumedByAnotherWorker() throws Exception {
        var id = submit();
        try (var other = target.getDataSource().getConnection(); var statement = other.createStatement()) {
            other.setAutoCommit(false);
            statement.execute("select pg_advisory_xact_lock(" + PostgresSandboxMigration.LOCK_KEY + ")");
            tick(false);
            assertEquals("PENDING", state(id));
            assertTrue(db.queryForObject("select next_attempt > now() from sandbox_commands",Boolean.class));
            assertNull(target.queryForObject("select to_regclass('s2d_meta.history')", String.class));
            other.commit();
        }
        worker = newWorker();
        db.update("update sandbox_commands set next_attempt=now()");
        tick(false);
        assertEquals("STAGING",state(id));
        assertEquals(1,target.queryForObject("select count(*) from s2d_meta.history",Integer.class));
        verify(docker,never()).prepare(any(),any());
    }

    @Test
    void stagingCannotSwitchVersionsAndHistoryCannotBeRewritten() {
        var id = submit();
        tick(false);
        plan(2, EXPAND);
        tick(false);
        assertEquals("MIGRATION_BLOCKED",state(id));
        verify(docker).retire(any());
        verify(docker,never()).prepare(any(),any());
        db.update("update sandbox_migrations set plan=?::jsonb where schema_version=1", CREATE.replace("note","description"));
        approve(1);
        var changed = submit();
        tick(false);
        assertEquals("MIGRATION_BLOCKED",state(changed));
        assertEquals(1,target.queryForObject("select count(*) from s2d_meta.history",Integer.class));
        assertEquals(0,target.queryForObject("select count(*) from information_schema.columns where table_schema='s2d_app' and column_name='active'",Integer.class));
    }

    @Test
    void noImplicitTargetsElevatedRolesOrUnverifiedAppliedStatus() {
        var saved = targets;
        targets = new SandboxDatabaseTargets(List.of());
        worker = newWorker();
        var id = submit();
        tick(false);
        assertEquals("DATABASE_DENIED", state(id));
        targets = saved;
        worker = newWorker();
        db.execute("alter role " + runtime + " createdb");
        id = submit();
        tick(false);
        assertEquals("DATABASE_DENIED", state(id));
        db.execute("alter role " + runtime + " nocreatedb");
        db.update("update sandbox_migrations set status='APPLIED'");
        id = submit();
        tick(false);
        assertEquals("MIGRATION_BLOCKED", state(id));
        assertNull(target.queryForObject("select to_regclass('s2d_app.orders')", String.class));
        verify(docker,never()).prepare(any(),any());
    }

    @Test
    void outOfBandSchemaDriftBlocksPreparationEvenWhenLedgerIsCurrent() {
        var id = submit();
        tick(false);
        assertEquals("STAGING", state(id));
        when(docker.prepare(any(),any())).thenReturn(new com.source2deploy.event.manifest.GroupInfrastructureResultEvent(
                id, UUID.randomUUID(), 1, project, "test", "private", null, Map.of("api","api"), null));
        target.execute("alter table s2d_app.orders alter column note set not null");
        tick(false);
        assertEquals("MIGRATION_BLOCKED", state(id));
        verify(docker,never()).prepare(any(),any());
        assertEquals(1,target.queryForObject("select count(*) from s2d_meta.history",Integer.class));
    }

    @Test
    void failureOnSecondDatabaseKeepsFirstCompatibleCommitButBlocksWholeGroup() throws Exception {
        String second = "billing_" + suffix;
        String login = "billing_owner_" + suffix;
        String user = "billing_user_" + suffix;
        db.execute("create role " + login + " login password 'fixture'");
        db.execute("create role " + user + " login password 'fixture'");
        db.execute("create database " + second + " owner " + login);
        db.execute("revoke all on database " + second + " from public");
        var other = new SandboxDatabaseTargets.Target(project, "test", "billing", second,
                pg.getHost(), pg.getFirstMappedPort(), login, dir.resolve("owner.txt"), user, null);
        targets = new SandboxDatabaseTargets(List.of(targets.targets().getFirst(),other));
        worker = newWorker();
        String otherImage = registry + "/" + project + "/billing@sha256:" + "b".repeat(64);
        db.update("insert into sandbox_services values (?,'test','billing',8080,false,10002,128,250,true,?,1)", project,second);
        db.update("insert into sandbox_image_reviews values (?,'test','billing',?,true,true,true,true,now()+interval '9 days')",
                project, otherImage);
        db.update("""
                insert into sandbox_migrations(project_id, environment, service_key, database_name, schema_version,
                    backwards_compatible, status, plan, runtime_role, access_mode)
                values (?,'test','billing',?,1,true,'PENDING',?::jsonb,?,'READ_WRITE')
                """, project, second, EXPAND, user);
        approve(1);
        var workload = new Workload(8080,Visibility.INTERNAL,null,Map.of());
        var cmd = new GroupInfrastructureRequestedEvent(UUID.randomUUID(),UUID.randomUUID(),1,project,"test",
                Map.of("api",image,"billing",otherImage),Map.of("api",workload,"billing",workload));
        tx.executeWithoutResult(t -> worker.receive(new DomainEvent<>(cmd.commandId(),"GroupInfrastructureRequestedEvent",
                project,cmd.releaseGroupId(),Instant.now(),1,cmd)));
        tick(false);
        assertEquals("MIGRATION_FAILED",state(cmd.commandId()));
        assertEquals("APPLIED",db.queryForObject("select status from sandbox_migrations where service_key='api'",String.class));
        assertEquals("FAILED",db.queryForObject("select status from sandbox_migrations where service_key='billing'",String.class));
        assertEquals(1,target.queryForObject("select count(*) from s2d_meta.history",Integer.class));
        app.update("insert into s2d_app.orders(note) values ('still compatible')");
        var failedTarget = new JdbcTemplate(new DriverManagerDataSource(
                "jdbc:postgresql://" + pg.getHost() + ":" + pg.getFirstMappedPort() + "/" + second, login, "fixture"));
        assertNull(failedTarget.queryForObject("select to_regclass('s2d_meta.history')",String.class));
        verify(docker,never()).prepare(any(),any());
    }

    @Test
    void rejectedImageStopsDatabaseChanges() {
        db.update("update sandbox_image_reviews set signature_verified=false");
        var id = submit();
        tick(false);
        assertEquals("IMAGE_REJECTED", state(id));
        assertNull(target.queryForObject("select to_regclass('s2d_app.orders')", String.class));
        verify(docker,never()).prepare(any(),any());
    }

    @Test
    void editedPlanUnsafeDdlAndVersionGapFailBeforeTargetWrites() {
        db.update("update sandbox_migrations set plan=?::jsonb", CREATE.replace("orders","stale"));
        var id = submit();
        tick(false);
        assertEquals("MIGRATION_BLOCKED", state(id));
        db.update("update sandbox_migrations set plan=?::jsonb", CREATE.replace("CREATE_TABLE","DROP_TABLE"));
        approve(1);
        id = submit();
        tick(false);
        assertEquals("MIGRATION_BLOCKED", state(id));
        db.update("update sandbox_migrations set plan=?::jsonb", CREATE);
        approve(1);
        plan(3, EXPAND);
        id = submit();
        tick(false);
        assertEquals("MIGRATION_BLOCKED", state(id));
        assertNull(target.queryForObject("select to_regclass('s2d_app.orders')",String.class));
        verify(docker,never()).prepare(any(),any());
    }
}
