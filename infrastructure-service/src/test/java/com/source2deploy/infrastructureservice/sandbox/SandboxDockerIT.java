package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.GroupRolloutControl;
import com.source2deploy.event.manifest.GroupRolloutControl.Operation;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent.Workload;
import com.source2deploy.event.manifest.ServiceDefinition.Readiness;
import com.source2deploy.event.manifest.ServiceDefinition.Visibility;
import org.junit.jupiter.api.Test;

import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** Explicit opt-in. Requires Docker Desktop, Buildx and cached Python and HAProxy images. */
@Testcontainers
@SpringBootTest(properties = {"release.sandbox.enabled=true", "release.sandbox.registry=localhost:5000/source2deploy"})
@org.springframework.test.annotation.DirtiesContext
class SandboxDockerIT {
    @org.junit.jupiter.api.io.TempDir static Path root;
    static ImageProofFixture proofs;

    @org.junit.jupiter.api.AfterAll
    static void closeRegistry() {
        if (proofs != null) proofs.close();
    }

    static final UUID project = UUID.randomUUID();
    @Container
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");
    @Container
    static PostgreSQLContainer<?> appPg = new PostgreSQLContainer<>("postgres:16-alpine")
            .withEnv("POSTGRES_HOST_AUTH_METHOD","scram-sha-256")
            .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
                    new PortBinding(Ports.Binding.bindIp("127.0.0.1"), ExposedPort.tcp(5432))));
    @Container static VaultFixture vault = new VaultFixture();
    @Container
    static KafkaContainer broker = new KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.6.1"));

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws Exception {
        registry.add("release.sandbox.sample-seconds",() -> "metrics".equals(System.getProperty("rollout.mode")) ? 3 : 15);
        proofs = new ImageProofFixture(root,project);
        registry.add("release.sandbox.registry", () -> proofs.registry);
        registry.add("release.sandbox.registry-scheme", () -> "http");
        registry.add("release.sandbox.trust-dir", proofs.trust::toString);
        registry.add("release.sandbox.evidence-dir", proofs.evidence::toString);
        registry.add("release.sandbox.vault-url",vault::endpoint);
        registry.add("release.sandbox.vault-readers",()->root.resolve("readers").toString());
        var file = Files.createTempFile("sandbox-test-", ".key");
        Files.writeString(file, "c".repeat(64));
        file.toFile().deleteOnExit();
        registry.add("spring.datasource.url", pg::getJdbcUrl);
        registry.add("spring.datasource.username", pg::getUsername);
        registry.add("spring.datasource.password", pg::getPassword);
        registry.add("spring.kafka.bootstrap-servers", broker::getBootstrapServers);
        registry.add("security.gateway.key-file", file::toString);
        var password = Files.createTempFile("sandbox-owner-", ".key");
        Files.writeString(password, "fixture");
        password.toFile().deleteOnExit();
        var prefix = "release.sandbox.targets[0].";
        registry.add(prefix + "project-id", project::toString);
        registry.add(prefix + "environment", () -> "test");
        registry.add(prefix + "service-key", () -> "api");
        registry.add(prefix + "database-name", () -> "orders");
        registry.add(prefix + "host", appPg::getHost);
        registry.add(prefix + "port", appPg::getFirstMappedPort);
        registry.add(prefix + "container-id", appPg::getContainerId);
        registry.add(prefix + "username", () -> "app_owner");
        registry.add(prefix + "password-file", password::toString);
        registry.add(prefix + "runtime-role", () -> "app_runtime");
    }

    @Autowired JdbcTemplate db;
    @Autowired KafkaTemplate<String, Object> kafka;
    @Autowired ObjectMapper json;

    final DockerCli docker = new DockerCli(new ObjectMapper());
    @Autowired DockerSandbox sandbox;
    @Autowired SandboxPolicy policy;
    private Process deploy;

    @Test
    void reconcileOnRealDocker() throws Exception {
        var prefix = proofs.registry + "/" + project + "/";
        var token = UUID.randomUUID();
        var pass = UUID.randomUUID();
        var store = vault.setup(root, project);
        var engine = docker.run("info","--format","{{.ID}}");
        db.update("insert into sandbox_nodes values (?,true,8192,8000)",engine);
        db.update("insert into sandbox_cluster_members values (?,'test',?)",project,engine);
        var command = UUID.randomUUID();
        var holder = "s2d-secrets-" + command + "-api";
        var image = build(prefix + "api");
        String scope = null;
        String mode = System.getProperty("rollout.mode", "manual");
        assertTrue(List.of("manual","healthy","timeout","unhealthy","rollback-failed","upgrade","metrics","cancel","cancel-switch").contains(mode));
        boolean automatic = !"manual".equals(mode);
        Process monitoring = null;
        try {
            if (automatic) {
                db.execute("create schema deploy_it");
                deploy = launchDeploy();
                if (mode.equals("metrics")) {
                    db.execute("create schema monitor_it");
                    monitoring = launch("monitoring","monitor_it");
                }
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(50)).until(() ->
                        db.queryForObject("select to_regclass('deploy_it.rollout_projects') is not null",Boolean.class));
                db.update("insert into deploy_it.rollout_projects values (?,'test',true)",project);
            }
            docker.run("tag", prefix + "api:fixture", prefix + "worker:fixture");
            var worker = digest(prefix + "worker");
            var request = new GroupInfrastructureRequestedEvent(command, proofs.release, 1,
                    project, "test", Map.of("api", image, "worker", worker),
                    Map.of("api", new Workload(8080, Visibility.PUBLIC, new Readiness("/", 40),
                                    Map.of("TOKEN", "s2d-secret://" + token + "/TOKEN",
                                            "PGPASSFILE","s2d-secret://" + pass + "/PGPASSFILE"), proofs.sign("api",image),
                                    Map.of("worker",GroupInfrastructureRequestedEvent.Condition.READY)),
                            "worker", new Workload(8080, Visibility.INTERNAL,
                                    new Readiness(List.of("unhealthy","rollback-failed","cancel").contains(mode) ? "/missing" : "/",
                                            mode.equals("timeout") ? 2 : 90),
                                    Map.of(), proofs.sign("worker",worker),Map.of())));
            scope = DockerSandbox.scope(request);
            var admin = new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                    appPg.getJdbcUrl(),appPg.getUsername(),appPg.getPassword()));
            admin.execute("create role app_owner login password 'fixture'");
            var password = UUID.randomUUID().toString();
            admin.execute("create role app_runtime login password '" + password + "'");
            admin.execute("create database orders owner app_owner");
            admin.execute("revoke all on database orders from public");
            db.update("""
                    insert into sandbox_services values
                    (?,'test','api',8080,true,10001,128,250,true,'orders',1),
                    (?,'test','worker',8080,false,10002,128,250,true,null,null)
                    """, project, project);
            db.update("insert into sandbox_secret_versions values (?,?,'test','api','TOKEN',true)", token, project);
            db.update("insert into sandbox_secret_versions values (?,?,'test','api','PGPASSFILE',true)", pass, project);
            db.update("""
                    insert into sandbox_migrations(project_id,environment,service_key,database_name,schema_version,
                        backwards_compatible,status,plan,runtime_role,access_mode)
                    values (?,'test','api','orders',1,true,'PENDING',?::jsonb,'app_runtime','READ_WRITE')
                    """, project, SandboxDatabaseTest.CREATE);
            db.update("update sandbox_migrations m set approved_by='operator', approved_digest=sandbox_migration_digest(m)");
            var grants = policy.authorize(request);
            assertThrows(SandboxPolicy.Denied.class, () -> sandbox.preflight(request,grants));
            var writer = root.resolve("writer.token");
            store.copyAndVerify(new VaultSecrets.Ref(project,"test","api","TOKEN",token),
                    "fixture".getBytes(StandardCharsets.UTF_8),writer);
            store.copyAndVerify(new VaultSecrets.Ref(project,"test","api","PGPASSFILE",pass),
                    ("s2d-db-10001:5432:orders:app_runtime:" + password + "\n").getBytes(StandardCharsets.UTF_8),writer);
            send(request);
            send(request);
            var prepared = result(request);
            assertNull(prepared.errorCode());
            assertEquals(2,db.queryForObject("select count(*) from sandbox_image_holds where protected_until='infinity'",Integer.class));
            assertEquals("APPLIED", db.queryForObject("select status from sandbox_migrations", String.class));
            var app = new JdbcTemplate(new org.springframework.jdbc.datasource.DriverManagerDataSource(
                    "jdbc:postgresql://" + appPg.getHost() + ":" + appPg.getFirstMappedPort() + "/orders", "app_runtime", password));
            app.update("insert into s2d_app.orders(note) values ('fixture')");
            assertEquals(scope, prepared.network());
            var proxy = scope + "-ingress-proxy";
            var proxyId = id(proxy);
            var apiName = prepared.containers().get("api");
            var internal = prepared.containers().get("worker");
            assertEquals(engine,db.queryForObject("select engine_id from sandbox_commands",String.class));
            assertFalse(db.queryForObject("select payload::text || result::text from sandbox_commands",String.class).contains(password));
            assertFalse(docker.inspect("container",apiName).toString().contains(password));
            assertEquals("tmpfs",docker.inspect("volume",holder).at("/Options/type").asText());
            if (!automatic) {
                var apiId = id(apiName);
                var internalId = id(internal);
                assertEquals("created", docker.inspect("container", apiName).at("/State/Status").asText());
                assertEquals(prepared, sandbox.prepare(request, grants));
                assertEquals(apiId, id(apiName));
                assertEquals(internalId, id(internal));
                docker.run("rm", internal);
                send(request);
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(60)).until(() ->
                        docker.inspect("container", internal) != null && db.queryForObject(
                                "select count(*) from sandbox_commands where status='PREPARED' and next_attempt is null and published_at is not null",
                                Integer.class) == 1);
                assertNotEquals(internalId, id(internal));
                assertEquals("fixture", app.queryForObject("select note from s2d_app.orders", String.class));
                assertEquals(proxyId, id(proxy));
                docker.run("update", "--cpus", "0.5", internal);
                assertThrows(SandboxUnavailable.class, () -> sandbox.prepare(request, grants));
                docker.run("update", "--cpus", "0.25", internal);
                docker.run("start", internal, apiName);
            } else {
                String foreignId = null;
                if ("rollback-failed".equals(mode)) {
                    org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(30)).until(() ->
                            "running".equals(docker.inspect("container",internal).at("/State/Status").asText()));
                    // Simulate an operator replacing a waiting container. Its name alone does not confer ownership.
                    docker.run("rm",apiName);
                    foreignId = docker.run("create","--pull=never","--network=none","--name",apiName,"python:3.12-alpine");
                }
                if ("cancel".equals(mode)) {
                    org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(30)).until(() ->
                            "running".equals(docker.inspect("container",internal).at("/State/Status").asText()));
                    db.update("update deploy_it.rollout_projects set enabled=false");
                    control(request,Operation.CANCEL);
                }
                if ("healthy".equals(mode)) {
                    org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(30)).until(() ->
                            "running".equals(docker.inspect("container",internal).at("/State/Status").asText()));
                    assertEquals("created",docker.inspect("container",apiName).at("/State/Status").asText());
                    db.update("update deploy_it.rollout_projects set enabled=false");
                    stopDeploy(deploy);
                    deploy = launchDeploy();
                }
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(90)).until(() ->
                        db.queryForObject("""
                                select exists(select from deploy_it.rollout_groups
                                where phase in ('HEALTHY','ROLLED_BACK','ROLLBACK_FAILED') and published_at is not null)
                                """,Boolean.class));
                var progress = json.readTree(db.queryForObject(
                        "select decision::text from deploy_it.rollout_groups",String.class)).path("payload");
                if ("rollback-failed".equals(mode)) {
                    assertEquals("ROLLBACK_FAILED",progress.path("phase").asText(),progress.toString());
                    assertEquals("RUNTIME_ERROR",progress.path("errorCode").asText());
                    assertEquals(foreignId,id(apiName));
                    assertNull(docker.inspect("container",internal));
                    assertEquals("PREPARED",db.queryForObject("select status from sandbox_commands",String.class));
                    // Remove only the exact foreign fixture created above. The worker must not do this itself.
                    docker.run("rm",foreignId);
                    db.update("update deploy_it.rollout_projects set enabled=false");
                    control(request,Operation.RETRY_ROLLBACK);
                    org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(45)).until(() ->
                            "ROLLED_BACK".equals(phase(request)));
                    assertEquals("RETIRED",db.queryForObject("select status from sandbox_commands",String.class));
                    assertNull(docker.inspect("volume",holder));
                    assertEquals("fixture",app.queryForObject("select note from s2d_app.orders",String.class));
                    return;
                }
                if (!List.of("healthy","upgrade","metrics","cancel-switch").contains(mode)) {
                    assertEquals("ROLLED_BACK",progress.path("phase").asText(),progress.toString());
                    assertEquals("cancel".equals(mode) ? "CANCELLED" : mode.toUpperCase(java.util.Locale.ROOT),
                            progress.path("errorCode").asText());
                    assertEquals("[\"worker\"]",progress.path("startOrder").toString());
                    assertNull(docker.inspect("container",internal));
                    assertNull(docker.inspect("container",apiName));
                    assertNull(docker.inspect("volume",holder));
                    assertEquals("fixture",app.queryForObject("select note from s2d_app.orders",String.class));
                    assertEquals("RETIRED",db.queryForObject("select status from sandbox_commands",String.class));
                    return;
                }
                assertEquals("HEALTHY",progress.path("phase").asText(),progress.toString());
                assertEquals("[\"worker\",\"api\"]",progress.path("startOrder").toString());
                assertEquals("HEALTHY",progress.at("/services/api/health").asText());
            }
            awaitHttp(prepared.loopbackPort(), "api", 200);
            awaitHttp(prepared.loopbackPort(), "worker", 403);
            assertEquals("200", docker.run("exec", apiName, "python", "-c",
                    "import urllib.request;print(urllib.request.urlopen('http://worker:8080',timeout=3).status)"));
            assertThrows(SandboxUnavailable.class, () -> docker.run("exec", internal, "ls", "/run/secrets/TOKEN"));
            assertEquals("fixture", docker.run("exec", apiName, "cat", "/run/secrets/TOKEN/value"));
            assertEquals("app_runtime|fixture",docker.run("exec","--env","LD_LIBRARY_PATH=/opt/pg",apiName,
                    "/opt/pg/psql","-XAtw","-c","select current_user,note from s2d_app.orders"));
            assertThrows(SandboxUnavailable.class,()->docker.run("exec","--env","LD_LIBRARY_PATH=/opt/pg",apiName,
                    "/opt/pg/psql","-XAtw","-c","select * from s2d_meta.history"));
            assertThrows(SandboxUnavailable.class,()->docker.run("exec","--env","LD_LIBRARY_PATH=/opt/pg",internal,
                    "/opt/pg/psql","-XAtw","-h","s2d-db-10001","-U","app_runtime","-d","orders","-c","select 1"));
            assertFalse(docker.inspect("container", apiName).at("/Mounts/0/RW").asBoolean(true));
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(20)).until(() ->
                    "healthy".equals(docker.inspect("container", apiName).at("/State/Health/Status").asText()));
            assertTrue(docker.inspect("container", internal).at("/HostConfig/PortBindings").isEmpty());
            assertEquals("blocked", docker.run("run", "--rm", "--network", scope + "-edge", "python:3.12-alpine",
                    "sh", "-c", "getent hosts worker || echo blocked"));
            var privateIp = docker.inspect("container", internal).at("/NetworkSettings/Networks/" + scope + "/IPAddress").asText();
            assertFalse(privateIp.isBlank());
            assertEquals("blocked", docker.run("run", "--rm", "--network", scope + "-edge", "python:3.12-alpine",
                    "python", "-c", "import socket;s=socket.socket();s.settimeout(2);print('blocked' if s.connect_ex(('"
                    + privateIp + "',8080)) else 'exposed')"));
            if (mode.equals("metrics")) {
                awaitStable(request);
                awaitHttp(prepared.loopbackPort(),"api",503,"/fail?private=must-not-leak");
                new RuntimeMonitoringFixture(json,kafka,broker.getBootstrapServers()).verify(request);
            }
            if (mode.equals("upgrade") || mode.equals("cancel-switch")) {
                upgrades(request,prepared.loopbackPort(),app,proxyId,mode.equals("cancel-switch"));
                return;
            }
            assertEquals(1, db.update("update sandbox_commands set status='RETIRING',next_attempt=now() where command_id=?",
                    request.commandId()));
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(30)).until(() ->
                    "RETIRED".equals(db.queryForObject("select status from sandbox_commands", String.class)));
            assertEquals(2,db.queryForObject("""
                    select count(*) from sandbox_image_holds where protected_until between now()+interval '6 days'
                      and now()+interval '7 days'
                    """,Integer.class));
            sandbox.retire(request);
            assertNull(docker.inspect("container",holder));
            assertNull(docker.inspect("volume",holder));
            assertNull(docker.inspect("container", internal));
            assertNull(docker.inspect("container", apiName));
            assertEquals(proxyId, id(proxy));
            assertTrue(docker.inspect("network", scope).path("Internal").asBoolean());
        } finally {
            if (monitoring != null) stopDeploy(monitoring);
            if (deploy != null) stopDeploy(deploy);
            if (scope != null) {
                for (var suffix : List.of("-api", "-worker", "-ingress-proxy")) cleanup("rm", "-f", scope + suffix);
                if (mode.equals("upgrade") || mode.equals("cancel-switch")) {
                    for (var suffix : List.of("-api","-worker")) cleanup("rm","-f",scope+"-green"+suffix);
                    cleanup("network","disconnect",scope+"-green",appPg.getContainerId());
                    cleanup("network","rm",scope+"-green");
                    for (var id : db.queryForList("select command_id from sandbox_commands",UUID.class)) {
                        if (id.equals(command)) continue;
                        cleanup("rm","-f","s2d-secrets-"+id+"-api");
                        cleanup("volume","rm","s2d-secrets-"+id+"-api");
                    }
                    cleanup("image","rm",prefix+"api:bad",prefix+"api:good");
                }
                cleanup("network","disconnect",scope,appPg.getContainerId());
                cleanup("network", "rm", scope + "-edge");
                cleanup("network", "rm", scope);
            }
            cleanup("rm","-f",holder);
            cleanup("volume","rm",holder);
            cleanup("image", "rm", prefix + "worker:fixture", prefix + "api:fixture");
        }
    }

    private void control(GroupInfrastructureRequestedEvent request, Operation operation) throws Exception {
        long revision = db.queryForObject("""
                select (decision#>>'{payload,revision}')::bigint from deploy_it.rollout_groups where command_id=?
                """,Long.class,request.commandId());
        var group = request.releaseGroupId();
        var command = new GroupRolloutControl(UUID.randomUUID(),request.commandId(),group,project,"test",
                request.manifestVersion(),operation,revision);
        var event = new DomainEvent<>(command.requestId(),"GroupRolloutControl",group,group,Instant.now(),1,command);
        for (int i=0;i<2;i++)
            kafka.send(KafkaTopics.GROUP_ROLLOUT_CONTROLS,group.toString(),event).get(10,TimeUnit.SECONDS);
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(20)).until(() ->
                db.queryForObject("""
                        select exists(select 1 from deploy_it.rollout_controls where request_id=?
                        and response#>>'{payload,outcome}'='APPLIED' and published_at is not null)
                        """,Boolean.class,command.requestId()));
    }

    private void upgrades(GroupInfrastructureRequestedEvent first, int port, JdbcTemplate app, String proxyId,
                          boolean cancelSwitch)
            throws Exception {
        String scope = DockerSandbox.scope(first);
        String firstApi = id(scope+"-api");
        awaitStable(first);
        // Lose the first successful switch transaction after Docker has already reattached HAProxy.
        // PostgreSQL sequences survive rollback, so the worker must replay exactly once.
        db.execute("create sequence switch_attempt");
        db.execute("""
                create function interrupt_once() returns trigger language plpgsql as $body$
                begin
                  if nextval('switch_attempt')=1 then
                    raise exception 'simulated interrupted switch';
                  end if;
                  return new;
                end; $body$
                """);
        db.execute("""
                create trigger interrupt_once before update of runtime_result on sandbox_commands
                for each row when (new.runtime_result#>>'{payload,outcome}'='SWITCHED')
                execute function interrupt_once()
                """);
        for (String version : List.of("bad","good")) {
            var next = candidate(first,version);
            send(next);
            send(next);
            org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(75)).until(() ->
                    db.queryForObject("select exists(select from deploy_it.rollout_groups where command_id=?)",
                            Boolean.class,next.commandId()));
            assertEquals(firstApi,id(scope+"-api"));
            awaitHttp(port,"api",200);
            assertEquals(first.commandId(),db.queryForObject("""
                    select previous_command_id from deploy_it.rollout_groups where command_id=?
                    """,UUID.class,next.commandId()));
            assertEquals(first.images().get("api"),db.queryForObject("""
                    select decision#>>'{payload,previous,images,api}' from deploy_it.rollout_groups where command_id=?
                    """,String.class,next.commandId()));
            if ("bad".equals(version)) {
                // The candidate passes Docker health but rejects requests bearing the public Host header.
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(75)).until(() ->
                        "SWITCHING".equals(phase(next)));
                awaitHttp(port,"api",503);
                if (cancelSwitch) control(next,Operation.CANCEL);
                stopDeploy(deploy);
                deploy = launchDeploy();
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(90)).until(() ->
                        List.of("ROLLED_BACK","ROLLBACK_FAILED","HEALTHY").contains(phase(next)));
                assertEquals("ROLLED_BACK",phase(next));
                assertEquals(cancelSwitch ? "CANCELLED" : "INGRESS_ERROR",db.queryForObject("""
                        select decision#>>'{payload,errorCode}' from deploy_it.rollout_groups where command_id=?
                        """,String.class,next.commandId()));
                assertNull(docker.inspect("container",scope+"-green-api"));
                assertEquals(firstApi,id(scope+"-api"));
                awaitStable(first);
                awaitHttp(port,"api",200);
            } else {
                awaitStable(next);
                org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(40)).until(() ->
                        "RETIRED".equals(db.queryForObject("select status from sandbox_commands where command_id=?",
                                String.class,first.commandId())));
                assertNull(docker.inspect("container",scope+"-api"));
                assertEquals(next.images().get("api"),docker.inspect("container",scope+"-green-api")
                        .at("/Config/Image").asText());
                assertEquals(2,db.queryForObject("""
                        select count(*) from sandbox_image_holds where command_id=?
                        and protected_until between now()+interval '6 days' and now()+interval '7 days'
                        """,Integer.class,first.commandId()));
                assertEquals(2L,db.queryForObject("select last_value from switch_attempt",Long.class));
                awaitHttp(port,"api",201);
            }
            assertEquals(proxyId,id(scope+"-ingress-proxy"));
            awaitHttp(port,"worker",403);
            assertEquals("fixture",app.queryForObject("select note from s2d_app.orders",String.class));
        }
    }

    private void awaitStable(GroupInfrastructureRequestedEvent request) {
        org.awaitility.Awaitility.await().atMost(Duration.ofSeconds(90)).until(() ->
                db.queryForObject("""
                        select exists(select from sandbox_commands c join deploy_it.rollout_groups g using(command_id)
                        where c.command_id=? and c.status='PREPARED' and c.stable and g.stable and g.phase='HEALTHY')
                        """,Boolean.class,request.commandId()));
    }

    private String phase(GroupInfrastructureRequestedEvent request) {
        return db.queryForObject("select phase from deploy_it.rollout_groups where command_id=?",
                String.class,request.commandId());
    }

    private GroupInfrastructureRequestedEvent candidate(GroupInfrastructureRequestedEvent first, String version)
            throws Exception {
        var group = UUID.randomUUID();
        var image = build(proofs.registry+"/"+project+"/api",version);
        assertNotEquals(first.images().get("api"),image);
        var images = Map.of("api",image,"worker",first.images().get("worker"));
        var workloads = new java.util.TreeMap<String,Workload>();
        for (var key : images.keySet()) {
            var spec = first.workloads().get(key);
            workloads.put(key,new Workload(spec.port(),spec.visibility(),spec.readiness(),spec.configRefs(),
                    proofs.sign(key,images.get(key),group),spec.requires()));
        }
        return new GroupInfrastructureRequestedEvent(UUID.randomUUID(),group,1,project,"test",images,workloads);
    }

    private Process launchDeploy() throws Exception {
        return launch("deploy","deploy_it");
    }

    private Process launch(String service, String schema) throws Exception {
        var jar = Path.of("../"+service+"-service/target/"+service+"-service-1.0.0-SNAPSHOT.jar").toAbsolutePath();
        assertTrue(Files.isRegularFile(jar),"Package "+service+"-service before enabling rollout.mode");
        var executable = root.resolve(service+".jar");
        if (!Files.exists(executable)) Files.copy(jar,executable);
        var key = Files.writeString(root.resolve(service+".key"),"c".repeat(64));
        var builder = new ProcessBuilder("java","-jar",executable.toString(),"--server.port=0",
                "--spring.kafka.consumer.properties.session.timeout.ms=12000",
                "--spring.datasource.url="+pg.getJdbcUrl()+(pg.getJdbcUrl().contains("?") ? "&" : "?")+"currentSchema="+schema,
                "--spring.kafka.bootstrap-servers="+broker.getBootstrapServers(),
                "--security.gateway.key-file="+key,"--release.rollout.worker-enabled=true");
        builder.environment().put("SPRING_DATASOURCE_USERNAME",pg.getUsername());
        builder.environment().put("SPRING_DATASOURCE_PASSWORD",pg.getPassword());
        return builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(
                Path.of("target/rollout-"+service+".log").toFile())).start();
    }

    private void stopDeploy(Process process) throws Exception {
        process.destroy();
        if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly().waitFor();
    }

    private void send(GroupInfrastructureRequestedEvent request) throws Exception {
        var event = new DomainEvent<>(request.commandId(), "GroupInfrastructureRequestedEvent", UUID.randomUUID(),
                request.releaseGroupId(), Instant.now(), 1, request);
        kafka.send(KafkaTopics.GROUP_INFRASTRUCTURE_EVENTS, request.releaseGroupId().toString(), event)
                .get(30, TimeUnit.SECONDS);
    }

    private com.source2deploy.event.manifest.GroupInfrastructureResultEvent result(GroupInfrastructureRequestedEvent request)
            throws Exception {
        try (var consumer = new KafkaConsumer<>(Map.of("bootstrap.servers", broker.getBootstrapServers(),
                "group.id", "test", "auto.offset.reset", "earliest"), new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(KafkaTopics.GROUP_INFRASTRUCTURE_RESULTS));
            for (int i = 0; i < 60; i++) {
                for (var record : consumer.poll(Duration.ofSeconds(1))) {
                    var event = json.readTree(record.value());
                    assertEquals(request.releaseGroupId().toString(), record.key());
                    assertEquals("GroupInfrastructureResultEvent", event.path("eventType").asText());
                    assertFalse(record.value().contains("s2d-secret://"));
                    return json.treeToValue(event.path("payload"),
                            com.source2deploy.event.manifest.GroupInfrastructureResultEvent.class);
                }
            }
        }
        throw new AssertionError("Missing infrastructure result");
    }

    private String id(String name) {
        return docker.inspect("container", name).path("Id").asText();
    }

    private String build(String repo) throws Exception {
        return build(repo,"fixture");
    }

    private String build(String repo, String version) throws Exception {
        String python = """
                import http.server
                class Handler(http.server.BaseHTTPRequestHandler):
                    def do_GET(self):
                        self.send_response(%d if self.headers.get('Host','').startswith('api.localhost') else 200)
                        self.end_headers()
                    do_HEAD = do_GET
                http.server.ThreadingHTTPServer(('',8080), Handler).serve_forever()
                """.formatted("bad".equals(version) ? 503 : 201);
        String command = "fixture".equals(version) ? json.writeValueAsString(List.of("python","-m","http.server","8080"))
                : json.writeValueAsString(List.of("python","-c",python));
        if ("metrics".equals(System.getProperty("rollout.mode"))) {
            var script = python.replace("201 if self.headers.get('Host','').startswith('api.localhost')",
                    "503 if self.path.startswith('/fail')");
            command = json.writeValueAsString(List.of("python","-c",script));
        }
        var build = new ProcessBuilder("docker","buildx","build","--quiet","--network=none","--provenance=false",
                "--sbom=false","--load","-t",repo + ":" + version,"-").inheritIO().redirectInput(ProcessBuilder.Redirect.PIPE).start();
        try (var input = build.getOutputStream()) {
            input.write("""
                    FROM postgres:16-alpine AS tools
                    RUN mkdir /client && cp -L /usr/local/bin/psql $(ldd /usr/local/bin/psql | awk '/=>/ {print $3}') /client/
                    FROM python:3.12-alpine
                    COPY --from=tools /client/ /opt/pg/
                    CMD %s
                    """.formatted(command).getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(build.waitFor(60, TimeUnit.SECONDS));
        assertEquals(0, build.exitValue());
        return digest(repo,version);
    }

    private String digest(String repo) {
        return digest(repo,"fixture");
    }

    private String digest(String repo, String version) {
        for (var digest : docker.inspect("image", repo + ":" + version).path("RepoDigests"))
            if (digest.asText().startsWith(repo + "@")) return digest.asText();
        throw new AssertionError("Missing local digest");
    }

    private void awaitHttp(int port, String host, int expected) throws Exception {
        awaitHttp(port,host,expected,"/");
    }

    private void awaitHttp(int port, String host, int expected, String path) throws Exception {
        String status = null;
        for (int i = 0; i < 30; i++) {
            try (var socket = new Socket("127.0.0.1", port)) {
                socket.setSoTimeout(3000);
                socket.getOutputStream().write(("GET "+path+" HTTP/1.1\r\nHost: " + host + ".localhost:" + port
                        + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                status = new String(socket.getInputStream().readNBytes(16), StandardCharsets.US_ASCII);
                if (status.contains(" " + expected + " ")) return;
            } catch (java.io.IOException notReady) {
                status = notReady.getMessage();
            }
            Thread.sleep(500);
        }
        fail("Unexpected HTTP response " + status);
    }

    private void cleanup(String... args) {
        try { docker.run(args); } catch (SandboxUnavailable ignored) {}
    }
}
