package com.source2deploy.buildservice;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.analysis.*;
import com.source2deploy.event.build.*;

import org.apache.commons.compress.archivers.tar.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.*;

import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

/** Explicit opt-in: executes Docker builds and runs only the fixed fixtures below. */
@Testcontainers
@org.springframework.test.annotation.DirtiesContext
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
@SpringBootTest(
        properties = {
            "build.mode=local",
            "build.poll-ms=100",
            "build.outbox-ms=100",
            "STORAGE_S3_ACCESS_KEY=buildtest",
            "STORAGE_S3_SECRET_KEY=buildtest123",
            "STORAGE_S3_BUCKET=snapshots"
        })
class BuildPipelineIT {
    static final UUID GROUP_PROJECT = UUID.randomUUID();
    static final boolean RECOVERY = Boolean.getBoolean("s2d.recovery");
    static final boolean SELF = Boolean.getBoolean("s2d.self");
    static final String COMMIT = SELF ? "b13809d0c855216deb7d34d954a85f6a79651d1c" : "a".repeat(40);
    static final String PIN = GROUP_PROJECT + "@" + COMMIT;
    @Container
    static final PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static final KafkaContainer broker =
            new KafkaContainer(
                    org.testcontainers.utility.DockerImageName.parse(
                            "confluentinc/cp-kafka:7.6.1"));

    @Container
    static final GenericContainer<?> minio =
            new GenericContainer<>("bitnamilegacy/minio:latest")
                    .withEnv("MINIO_ROOT_USER", "buildtest")
                    .withEnv("MINIO_ROOT_PASSWORD", "buildtest123")
                    .withExposedPorts(9000)
                    .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000));

    @Container
    static final GenericContainer<?> registry =
            new GenericContainer<>("registry:2")
                    .withExposedPorts(5000)
                    .waitingFor(Wait.forHttp("/v2/"));

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry r) throws IOException {
        var gateway =
                java.nio.file.Files.writeString(
                        java.nio.file.Files.createTempFile("s2d-build-test", ".key"),
                        "e".repeat(64));
        gateway.toFile().deleteOnExit();
        r.add("security.gateway.key-file", gateway::toString);
        r.add("spring.datasource.url", pg::getJdbcUrl);
        r.add("spring.datasource.username", pg::getUsername);
        r.add("spring.datasource.password", pg::getPassword);
        r.add("spring.kafka.bootstrap-servers", broker::getBootstrapServers);
        r.add("STORAGE_S3_ENDPOINT", () -> "http://localhost:" + minio.getMappedPort(9000));
        r.add("RELEASE_BUILD_TRUSTED_SOURCE", () -> PIN);
        if (RECOVERY) r.add("build.poll-ms", () -> "3600000");
        r.add("BUILD_WORKER_CONCURRENCY", () -> "2");
        r.add("BUILD_REGISTRY", () -> "http://localhost:" + registry.getMappedPort(5000));
    }

    @Autowired KafkaTemplate<String, Object> kafka;
    @Autowired JdbcTemplate db;
    @Autowired org.springframework.test.web.servlet.MockMvc api;
    @Autowired S3Client storage;
    final UUID project = UUID.randomUUID();
    final UUID snapshot = UUID.randomUUID();
    final UUID job = UUID.randomUUID();
    final UUID deployment = UUID.randomUUID();
    final UUID stage = UUID.randomUUID();

    @BeforeEach
    void bucket() {
        if (storage.listBuckets().buckets().isEmpty())
            storage.createBucket(b -> b.bucket("snapshots"));
    }

    void submit(Map<String, String> files, BuildConfigurationDto cfg, String tool, boolean corrupt)
            throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var tar = new TarArchiveOutputStream(new GZIPOutputStream(bytes))) {
            for (var entry : files.entrySet()) {
                var file = new TarArchiveEntry("api/" + entry.getKey());
                byte[] content = entry.getValue().getBytes(StandardCharsets.UTF_8);
                file.setSize(content.length);
                tar.putArchiveEntry(file);
                tar.write(content);
                tar.closeArchiveEntry();
            }
        }
        String key = "projects/" + project + "/sources/" + snapshot + ".tar.gz";
        storage.putObject(
                b -> b.bucket("snapshots").key(key), RequestBody.fromBytes(bytes.toByteArray()));
        String checksum =
                HexFormat.of()
                        .formatHex(
                                MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()));
        var plan =
                cfg == null
                        ? BuildPlanDto.existingDockerfile(
                                snapshot, "api", "api", "api/docker/Dockerfile", 8080)
                        : BuildPlanDto.generatedConfig(snapshot, "api", "api", cfg, 8080);
        var request =
                new BuildRequestedEvent(
                        job,
                        deployment,
                        stage,
                        project,
                        snapshot,
                        "repo",
                        "main",
                        "12345678",
                        "s3://snapshots/" + key,
                        plan.dockerfilePath(),
                        tool,
                        plan,
                        Instant.now(),
                        corrupt ? "0".repeat(64) : checksum,
                        (long) bytes.size(),
                        Instant.now().plusSeconds(240),
                        "fixture");
        var event = DomainEvent.of("BuildRequestedEvent", deployment, deployment, request);
        for (int i = 0; i < 2; i++)
            kafka.send(KafkaTopics.BUILD_EVENTS, deployment.toString(), event)
                    .get(20, TimeUnit.SECONDS);
        await().atMost(Duration.ofSeconds(250))
                .until(
                        () ->
                                db.queryForObject(
                                                "select count(*) from build_outbox where job_id=?"
                                                    + " and topic='build.events' and published_at"
                                                    + " is not null",
                                                Integer.class,
                                                job)
                                        == 1);
    }

    @org.junit.jupiter.api.io.TempDir java.nio.file.Path tmp;

    private void add(TarArchiveOutputStream tar, String name, byte[] data) throws IOException {
        var file = new TarArchiveEntry(name);
        file.setSize(data.length);
        tar.putArchiveEntry(file);
        tar.write(data);
        tar.closeArchiveEntry();
    }

    // Docker Desktop's daemon may have a different loopback interface. Fetch by digest from the
    // test JVM.
    private void importVerified(String repo, String digest, String local) throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var client = HttpClient.newHttpClient();
        String base = "http://" + repo.replaceFirst("/", "/v2/") + "/";
        var archive = tmp.resolve("image.tar");
        try (var tar = new TarArchiveOutputStream(java.nio.file.Files.newOutputStream(archive))) {
            var manifest =
                    client.send(
                            HttpRequest.newBuilder(URI.create(base + "manifests/" + digest))
                                    .header("Accept", "application/vnd.oci.image.manifest.v1+json")
                                    .build(),
                            HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, manifest.statusCode());
            assertEquals(
                    digest,
                    "sha256:"
                            + HexFormat.of()
                                    .formatHex(
                                            MessageDigest.getInstance("SHA-256")
                                                    .digest(manifest.body())));
            var spec = mapper.readTree(manifest.body());
            var blobs = new ArrayList<String>();
            blobs.add(spec.path("config").path("digest").asText());
            spec.path("layers").forEach(l -> blobs.add(l.path("digest").asText()));
            for (String sha : new LinkedHashSet<>(blobs)) {
                var bytes =
                        client.send(
                                        HttpRequest.newBuilder(URI.create(base + "blobs/" + sha))
                                                .build(),
                                        HttpResponse.BodyHandlers.ofByteArray())
                                .body();
                assertEquals(
                        sha,
                        "sha256:"
                                + HexFormat.of()
                                        .formatHex(
                                                MessageDigest.getInstance("SHA-256")
                                                        .digest(bytes)));
                add(tar, sha.substring(7), bytes);
            }
            add(
                    tar,
                    "manifest.json",
                    mapper.writeValueAsBytes(
                            List.of(
                                    Map.of(
                                            "Config",
                                            blobs.getFirst().substring(7),
                                            "RepoTags",
                                            List.of(local),
                                            "Layers",
                                            blobs.stream()
                                                    .skip(1)
                                                    .map(x -> x.substring(7))
                                                    .toList()))));
        }
        docker("load", "-i", archive.toString());
    }

    void runAndCheck() throws Exception {
        var row =
                db.queryForMap(
                        "select status,error_code,image_digest from build_jobs where id=?", job);
        assertEquals("SUCCESS", row.get("status"), row.toString());
        String repo =
                db.queryForObject(
                        "select repository_name from container_images where build_job_id=?",
                        String.class,
                        job);
        checkHttp(job, repo, (String) row.get("image_digest"), "s2d-ready");
    }

    private void checkHttp(UUID job, String repo, String digest, String expected) throws Exception {
        String ref = "s2d-test:" + job;
        importVerified(repo, digest, ref);
        String name = "s2d-smoke-" + job;
        try {
            docker("run", "--pull=never", "--name", name, "--detach", "-p", "127.0.0.1::8080", ref);
            String addr = docker("port", name, "8080/tcp").trim();
            var client = HttpClient.newHttpClient();
            await().ignoreExceptions()
                    .atMost(Duration.ofSeconds(25))
                    .until(() -> {
                        var response = client.send(HttpRequest.newBuilder(URI.create("http://" + addr + "/"))
                                .timeout(Duration.ofSeconds(3)).GET().build(), HttpResponse.BodyHandlers.ofString());
                        return response.statusCode() == 200 && expected.equals(response.body().trim());
                    });
        } finally {
            docker("rm", "-f", name);
            docker("image", "rm", ref);
        }
    }

    static String docker(String... args) throws Exception {
        var command = new ArrayList<>(List.of("docker"));
        command.addAll(Arrays.asList(args));
        var p = new ProcessBuilder(command).redirectErrorStream(true).start();
        var data = new ByteArrayOutputStream();
        var drain =
                Thread.startVirtualThread(
                        () -> {
                            try {
                                p.getInputStream().transferTo(data);
                            } catch (IOException ignored) {
                            }
                        });
        if (!p.waitFor(90, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            fail("Docker timeout");
        }
        drain.join();
        String output = data.toString(StandardCharsets.UTF_8);
        assertEquals(0, p.exitValue(), output);
        return output;
    }

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(
            named = "s2d.workflow",
            matches = "true")
    void deploymentThroughAllWorkers() throws Exception {
        assertFalse(RECOVERY && SELF, "Run self-build and worker recovery in separate invocations");
        var processes = new ArrayList<Process>();
        var logs =
                java.nio.file.Files.createDirectories(
                        java.nio.file.Path.of("target", RECOVERY ? "recovery-logs" : "workflow-logs").toAbsolutePath());
        var keyFile = java.nio.file.Files.writeString(tmp.resolve("gateway.key"), "e".repeat(64));
        int port;
        try (var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        try {
            ProcessBuilder worker = null;
            for (String service :
                    List.of(
                            "deployment",
                            "source",
                            "analyzer",
                            "infrastructure",
                            "deploy",
                            "monitoring")) {
                if (RECOVERY && (service.equals("deploy") || service.equals("infrastructure"))) continue;
                String schema = "it_" + service;
                db.execute("CREATE SCHEMA " + schema);
                var target =
                        java.nio.file.Path.of("..", service + "-service", "target")
                                .toAbsolutePath()
                                .normalize();
                var jar = target.resolve(service + "-service-1.0.0-SNAPSHOT.jar");
                assertTrue(
                        java.nio.file.Files.exists(jar), "Package the service jars first: " + jar);
                var args =
                        new ArrayList<>(List.of("java", "-XX:ActiveProcessorCount=2", "-Xmx256m"));
                if ("source".equals(service)) {
                    args.addAll(
                            List.of(
                                    "-Dloader.path=" + target.resolve("test-classes"),
                                    "-Dloader.main=com.source2deploy.fixtures.PipelineSource",
                                    "-cp",
                                    jar.toString(),
                                    "org.springframework.boot.loader.launch.PropertiesLauncher"));
                } else args.addAll(List.of("-jar", jar.toString()));
                var proc =
                        new ProcessBuilder(args)
                                .redirectErrorStream(true)
                                .redirectOutput(logs.resolve(service + ".log").toFile());
                var env = proc.environment();
                if (RECOVERY && service.equals("source")) env.put("S2D_FIXTURE_RUN", GROUP_PROJECT.toString());
                env.put("SERVER_ADDRESS", "127.0.0.1");
                env.put("SERVER_PORT", service.equals("deployment") ? "" + port : "0");
                env.put("GATEWAY_KEY_FILE", keyFile.toString());
                env.put("KAFKA_BOOTSTRAP_SERVERS", broker.getBootstrapServers());
                env.put("SPRING_DATASOURCE_URL", pg.getJdbcUrl() + "&currentSchema=" + schema);
                env.put("SPRING_DATASOURCE_USERNAME", pg.getUsername());
                env.put("SPRING_DATASOURCE_PASSWORD", pg.getPassword());
                env.put("STORAGE_S3_ENDPOINT", "http://localhost:" + minio.getMappedPort(9000));
                env.put("STORAGE_S3_ACCESS_KEY", "buildtest");
                env.put("STORAGE_S3_SECRET_KEY", "buildtest123");
                env.put("STORAGE_S3_BUCKET", "snapshots");
                env.put("BUILD_REGISTRY", "http://localhost:" + registry.getMappedPort(5000));
                env.put("RELEASE_BUILD_TRUSTED_SOURCE", PIN);
                env.put("RELEASE_BUILD_CAPACITY", "3");
                env.put("DEPLOYMENT_OUTBOX_POLL_MS", "200");
                env.put("SOURCE_OUTBOX_POLL_MS", "200");
                if (RECOVERY && service.equals("deployment")) {
                    worker = new ProcessBuilder("java", "-XX:ActiveProcessorCount=2", "-Xmx256m",
                            "-Djava.io.tmpdir=" + tmp.toAbsolutePath(), "-jar", "target/build-service-1.0.0-SNAPSHOT.jar")
                            .redirectErrorStream(true).redirectOutput(logs.resolve("worker.log").toFile());
                    worker.environment().putAll(env);
                    worker.environment().putAll(Map.of("SERVER_PORT","0","SPRING_DATASOURCE_URL", pg.getJdbcUrl(),
                            "BUILD_MODE","local","BUILD_LEASE_SECONDS","10","SPRING_KAFKA_LISTENER_AUTO_STARTUP","false"));
                }
                processes.add(proc.start());
            }
            var client = HttpClient.newHttpClient();
            String host = "http://127.0.0.1:" + port;
            await().atMost(Duration.ofSeconds(120))
                    .until(
                            () -> {
                                assertTrue(
                                        processes.stream().allMatch(Process::isAlive),
                                        "Service stopped, inspect " + logs);
                                try {
                                    return client.send(
                                                            HttpRequest.newBuilder(
                                                                            URI.create(
                                                                                    host
                                                                                            + "/actuator/health"))
                                                                    .build(),
                                                            HttpResponse.BodyHandlers.discarding())
                                                    .statusCode()
                                            == 200;
                                } catch (IOException ex) {
                                    return false;
                                }
                            });
            if (RECOVERY) {
                db.update("insert into it_deployment.release_project_grants values (?, 'dev', 'fixture', ?)",
                        GROUP_PROJECT, "https://github.com/example/fixture.git");
                recovery(client, host, Objects.requireNonNull(worker), processes);
                return;
            }
            if (SELF) {
                db.update("insert into it_deployment.release_project_grants values (?, 'dev', 'fixture', ?)",
                        GROUP_PROJECT, "https://github.com/example/fixture.git");
                verifyReleaseGroup(client, host, List.of("analyzer-service", "auth-service", "build-service",
                        "deploy-service", "deployment-service", "gateway-service", "infrastructure-service",
                        "monitoring-service", "project-service", "source-service"), Map.of());
                return;
            }
            for (String branch : List.of("main", "bad", "cancel", "no-app", "node")) {
                var json = new com.fasterxml.jackson.databind.ObjectMapper();
                var body =
                        json.writeValueAsString(
                                Map.of(
                                        "projectId",
                                        project,
                                        "branch",
                                        branch,
                                        "repositoryUrl",
                                        "https://github.com/example/fixture.git"));
                String path = host + "/api/v1/deployments";
                var post =
                        HttpRequest.newBuilder(URI.create(path))
                                .header("Content-Type", "application/json")
                                .header("X-S2D-Gateway-Key", "e".repeat(64))
                                .header("X-S2D-User-Subject", "fixture")
                                .header("Idempotency-Key", branch)
                                .POST(HttpRequest.BodyPublishers.ofString(body))
                                .build();
                var response = client.send(post, HttpResponse.BodyHandlers.ofString());
                assertEquals(201, response.statusCode(), response.body());
                UUID dep =
                        UUID.fromString(
                                json.readTree(response.body()).path("data").path("id").asText());
                var duplicate = client.send(post, HttpResponse.BodyHandlers.ofString());
                assertEquals(200, duplicate.statusCode());
                assertEquals(
                        dep.toString(),
                        json.readTree(duplicate.body()).path("data").path("id").asText());
                if (branch.equals("cancel")) {
                    await().atMost(Duration.ofSeconds(60))
                            .until(
                                    () ->
                                            db.queryForObject(
                                                            "select count(*) from build_jobs where"
                                                                    + " deployment_id=? and"
                                                                    + " status='BUILDING'",
                                                            Integer.class,
                                                            dep)
                                                    == 1);
                    var cancel =
                            HttpRequest.newBuilder(URI.create(path + "/" + dep + "/cancel"))
                                    .header("X-S2D-Gateway-Key", "e".repeat(64))
                                    .POST(HttpRequest.BodyPublishers.noBody())
                                    .build();
                    assertEquals(
                            200,
                            client.send(cancel, HttpResponse.BodyHandlers.discarding())
                                    .statusCode());
                }
                String expected =
                        switch (branch) {
                            case "bad", "no-app" -> "FAILED";
                            case "cancel" -> "CANCELLED";
                            default -> "COMPLETED";
                        };
                await().atMost(Duration.ofSeconds(120))
                        .until(
                                () -> {
                                    assertTrue(
                                            processes.stream().allMatch(Process::isAlive),
                                            "Service stopped, inspect " + logs);
                                    return List.of("COMPLETED", "FAILED", "CANCELLED")
                                            .contains(
                                                    db.queryForObject(
                                                            "select status from"
                                                                + " it_deployment.deployments where"
                                                                + " id=?",
                                                            String.class,
                                                            dep));
                                });
                var row =
                        db.queryForMap(
                                "select status,error_code,image_repository,image_digest from"
                                        + " it_deployment.deployments where id=?",
                                dep);
                System.out.println("Workflow " + branch + " " + row);
                assertEquals(expected, row.get("status"), row.toString());
                assertEquals(
                        expected.equals("COMPLETED") ? 1 : 0,
                        db.queryForObject(
                                """
                                select count(*) from it_deployment.deployment_outbox_events
                                where deployment_id=? and event_type='InfrastructureRequestedEvent'
                                """,
                                Integer.class,
                                dep));
                if (expected.equals("COMPLETED")) {
                    assertEquals(
                            row.get("image_repository") + "@" + row.get("image_digest"),
                            db.queryForObject(
                                    "select image_url from it_deploy.application_releases where"
                                            + " deployment_id=?",
                                    String.class,
                                    dep));
                    await().atMost(Duration.ofSeconds(15))
                            .until(
                                    () ->
                                            db.queryForObject(
                                                            "select count(*) from"
                                                                + " it_monitoring.deployment_logs"
                                                                + " where deployment_id=?",
                                                            Integer.class,
                                                            dep)
                                                    > 0);
                }
                if (branch.equals("bad"))
                    assertEquals("DOCKER_BUILD_FAILED", row.get("error_code"));
                if (branch.equals("no-app"))
                    assertEquals(
                            0,
                            db.queryForObject(
                                    "select count(*) from build_jobs where deployment_id=?",
                                    Integer.class,
                                    dep));
            }
            db.update("insert into it_deployment.release_project_grants values (?, 'dev', 'fixture', ?)",
                    GROUP_PROJECT, "https://github.com/example/fixture.git");
            verifyReleaseGroup(client, host, List.of("app-6", "app-7"), Map.of());
            verifyReleaseGroup(client, host, List.of("app-1", "app-2", "app-3"),
                    Map.of("app-3", Map.of("imageInputs", Map.of("S2D_IMAGE_BASE", "app-1"))));
        } finally {
            for (Process p : processes) p.destroy();
            for (Process p : processes) if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly();
        }
    }

    private void recovery(HttpClient client, String host, ProcessBuilder worker, List<Process> processes)
            throws Exception {
        Process first = worker.start();
        processes.add(first);
        var restart = approveGroup(client, host, List.of("app-8"), Map.of());
        UUID job = runningJob(restart.id());
        assertTrue(first.isAlive());
        var descendants = first.descendants().toList();
        first.destroyForcibly();
        assertTrue(first.waitFor(15, TimeUnit.SECONDS));
        descendants.forEach(p -> { if (p.isAlive()) p.destroyForcibly(); });
        var replacement = worker.redirectOutput(worker.redirectOutput().file().toPath()
                .resolveSibling("worker-restarted.log").toFile()).start();
        processes.add(replacement);
        expectGroup(restart.id(), "BUILD_SUCCEEDED");
        assertTrue(replacement.isAlive());
        assertEquals(2, db.queryForObject("select attempt from build_jobs where id=?", Integer.class, job));
        assertEquals(1, db.queryForObject("select count(*) from build_outbox where job_id=? and topic='group.build.events'",
                Integer.class, job));
        System.out.println("Recovery restarted worker reclaimed " + job);

        var failed = approveGroup(client, host, List.of("app-4", "app-2", "app-1"),
                Map.of("app-2", Map.of("imageInputs", Map.of("S2D_IMAGE_BASE", "app-4"))));
        expectGroup(failed.id(), "BUILD_FAILED");
        var sibling = child(failed.id(), "app-1");
        assertNotNull(sibling.get("image_digest"));
        assertEquals("BLOCKED", child(failed.id(), "app-2").get("status"));
        var old = child(failed.id(), "app-4");
        assertEquals("DOCKER_BUILD_FAILED", old.get("error_code"));
        var retry = groupRequest(failed.url() + "/services/app-4/retry", "retry-4", "");
        for (int i = 0; i < 2; i++)
            assertEquals(202, client.send(retry, HttpResponse.BodyHandlers.discarding()).statusCode());
        expectGroup(failed.id(), "BUILD_FAILED");
        assertEquals(sibling, child(failed.id(), "app-1"));
        assertNotEquals(old.get("build_job_id"), child(failed.id(), "app-4").get("build_job_id"));
        assertEquals(2, db.queryForObject("select count(distinct stage_execution_id) from it_deployment.release_build_attempts where deployment_id=?",
                Integer.class, old.get("id")));
        // A deterministic Dockerfile error must fail again on the same approved snapshot.
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
        var event = mapper.readValue(db.queryForObject(
                "select envelope::text from build_outbox where job_id=? and topic='group.build.events'",
                String.class, old.get("build_job_id")), DomainEvent.class);
        var stale = DomainEvent.of(event.eventType(), event.aggregateId(), event.correlationId(), event.payload());
        for (var replay : List.of(event, event, stale))
            kafka.send(KafkaTopics.GROUP_BUILD_EVENTS, event.aggregateId().toString(), replay).get(20, TimeUnit.SECONDS);
        await().atMost(Duration.ofSeconds(30)).until(() -> db.queryForObject("""
                select count(*) from it_deployment.deployment_inbox_events where event_id=? and outcome='IGNORED'
                """, Integer.class, stale.eventId()) == 1);
        assertEquals(1, db.queryForObject("select count(*) from it_deployment.deployment_inbox_events where event_id=?",
                Integer.class, event.eventId()));
        System.out.println("Recovery retry kept sibling digest and rejected replay");

        var cancel = approveGroup(client, host, List.of("app-5"), Map.of());
        UUID cancelled = runningJob(cancel.id());
        assertEquals(202, client.send(groupRequest(cancel.url() + "/cancel", "cancel-group", ""),
                HttpResponse.BodyHandlers.discarding()).statusCode());
        expectGroup(cancel.id(), "CANCELLED");
        assertEquals("CANCELLED", db.queryForObject("select status from build_jobs where id=?", String.class, cancelled));

        var timeout = approveGroup(client, host, List.of("app-9", "app-7"),
                Map.of("app-7", Map.of("imageInputs", Map.of("S2D_IMAGE_BASE", "app-9"))));
        UUID late = runningJob(timeout.id());
        db.update("update it_deployment.release_build_attempts set deadline_at=now()-interval '1 second' where job_id=?", late);
        expectGroup(timeout.id(), "BUILD_FAILED");
        await().atMost(Duration.ofSeconds(100)).until(() -> db.queryForObject("""
                select count(*) from build_outbox o join it_deployment.deployment_inbox_events i on i.event_id=o.event_id
                where o.job_id=? and i.outcome='IGNORED' and i.event_type='BuildCompletedEvent'
                """, Integer.class, late) == 1);
        assertEquals("BUILD_TIMEOUT", child(timeout.id(), "app-9").get("error_code"));
        assertNull(child(timeout.id(), "app-9").get("image_digest"));
        assertEquals("BLOCKED", child(timeout.id(), "app-7").get("status"));
        assertEquals(202, client.send(groupRequest(timeout.url() + "/services/app-9/retry", "retry-9", ""),
                HttpResponse.BodyHandlers.discarding()).statusCode());
        expectGroup(timeout.id(), "BUILD_SUCCEEDED");
        assertNotEquals(late, child(timeout.id(), "app-9").get("build_job_id"));
        var unblocked = (UUID) child(timeout.id(), "app-7").get("build_job_id");
        assertNotNull(unblocked);
        var producer = child(timeout.id(), "app-9");
        String repository = db.queryForObject("select repository_name from container_images where build_job_id=?",
                String.class, producer.get("build_job_id"));
        runRecoveredImage(unblocked, repository + "@" + producer.get("image_digest"));
        System.out.println("Recovery retry after timeout unblocked dependent and verified HTTP");
        assertEquals(0, db.queryForObject("""
                select count(*) from it_deployment.deployment_outbox_events
                where topic in ('infrastructure.events','group.infrastructure.events')
                """, Integer.class));
        assertEquals(0, db.queryForObject("""
                select count(*) from (
                    select build_logs as data from build_jobs union all select envelope::text from build_outbox
                    union all select payload from it_deployment.deployment_outbox_events
                    union all select message from it_monitoring.deployment_logs
                ) logs where data like '%s2d-private-canary%' or data like '%s2d-output-canary%'
                """, Integer.class));
        System.out.println("Recovery cancellation, timeout, late success and redaction verified");
    }

    private void runRecoveredImage(UUID id, String expectedInput) throws Exception {
        var image = db.queryForMap("select repository_name, image_digest from container_images where build_job_id=?", id);
        String ref = "s2d-canary:" + id;
        importVerified((String) image.get("repository_name"), (String) image.get("image_digest"), ref);
        try {
            assertEquals(expectedInput, docker("image", "inspect", "--format", "{{.Config.Labels.base}}", ref).trim());
            assertEquals("", docker("run", "--rm", "--network=none", "--entrypoint", "sh", ref,
                    "-c", "test ! -e /fixture/.env && ! grep -r -l s2d-private-canary /www /common.txt").trim());
        } finally {
            docker("image", "rm", ref);
        }
        checkHttp(id, (String) image.get("repository_name"), (String) image.get("image_digest"), "app-7");
    }

    private Map<String,Object> child(UUID group, String key) {
        return db.queryForMap("""
                select id,status,build_job_id,image_digest,error_code from it_deployment.deployments
                where release_group_id=? and service_key=?
                """, group, key);
    }

    private UUID runningJob(UUID group) {
        return await().atMost(Duration.ofSeconds(110)).until(() -> db.queryForList("""
                select j.id from build_jobs j join it_deployment.deployments d on d.build_job_id=j.id
                where d.release_group_id=? and j.status='BUILDING' and j.build_logs like '%BUILDING_IMAGE%'
                """, UUID.class, group).stream().findFirst().orElse(null), Objects::nonNull);
    }

    private void expectGroup(UUID group, String expected) {
        await().atMost(Duration.ofSeconds(150)).until(() -> expected.equals(db.queryForObject(
                "select status from it_deployment.release_groups where id=?", String.class, group)));
    }

    private record Group(UUID id, String url, HttpRequest get, com.fasterxml.jackson.databind.JsonNode draft) {}

    private Group approveGroup(HttpClient client, String host, List<String> selected,
                               Map<String, ?> overrides) throws Exception {
        int count = selected.size();
        String key = "group-" + selected.getFirst();
        UUID project = GROUP_PROJECT;
        String repo = "https://github.com/example/fixture.git";
        String url = host + "/api/v1/release-groups";
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var create = json.writeValueAsString(Map.of("projectId", project, "branch", SELF ? "self-build" : "release-group",
                "repositoryUrl", repo, "environment", "dev"));
        var request = groupRequest(url, "create-" + key, create);
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(202, response.statusCode(), response.body());
        var group = UUID.fromString(json.readTree(response.body()).at("/data/id").asText());
        var replay = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(202, replay.statusCode(), replay.body());
        assertEquals(group.toString(), json.readTree(replay.body()).at("/data/id").asText());
        UUID coordinator = db.queryForObject(
                "select coordinator_id from it_deployment.release_groups where id=?", UUID.class, group);
        await().atMost(Duration.ofSeconds(60)).until(() -> db.queryForObject(
                "select status from it_deployment.release_groups where id=?", String.class, group)
                .matches("AWAITING_APPROVAL|FAILED"));
        var get = HttpRequest.newBuilder(URI.create(url + "/" + group))
                .header("X-S2D-Gateway-Key", "e".repeat(64)).header("X-S2D-User-Subject", "fixture").build();
        var draft = json.readTree(client.send(get, HttpResponse.BodyHandlers.ofString()).body()).required("data");
        assertEquals("AWAITING_APPROVAL", draft.path("status").asText(), draft.toString());
        assertEquals(10, draft.at("/proposal/draft/services").size());
        assertEquals(0, draft.path("children").size());
        assertEquals(0, db.queryForObject("select count(*) from build_jobs where deployment_id=?", Integer.class, coordinator));
        assertEquals(1, db.queryForObject("select count(*) from it_source.sources where deployment_id=?", Integer.class, coordinator));
        String approval = json.writeValueAsString(Map.of("manifestVersion", 1, "selectedServices", selected,
                "overrides", overrides, "failurePolicy", "ALL_OR_NOTHING", "maxParallelBuilds", 2));
        var approve = groupRequest(url + "/" + group + "/approve", "approve-" + key, approval);
        var accepted = client.send(approve, HttpResponse.BodyHandlers.ofString());
        assertEquals(202, accepted.statusCode(), accepted.body());
        assertEquals(json.readTree(accepted.body()).required("data"),
                json.readTree(client.send(approve, HttpResponse.BodyHandlers.ofString()).body()).required("data"));
        assertEquals(count, db.queryForObject("""
                select count(*) from it_deployment.deployments d join it_source.sources s
                on d.source_snapshot_id=s.id and d.archive_checksum=s.archive_checksum
                where d.release_group_id=? and d.service_key is not null and s.deployment_id=?
                """, Integer.class, group, coordinator));
        return new Group(group, url + "/" + group, get, draft);
    }

    private void verifyReleaseGroup(HttpClient client, String host, List<String> selected,
                                    Map<String, ?> overrides) throws Exception {
        var approved = approveGroup(client, host, selected, overrides);
        var group = approved.id();
        var draft = approved.draft();
        var get = approved.get();
        var project = GROUP_PROJECT;
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        int count = selected.size();
        await().atMost(Duration.ofSeconds(SELF ? 3600 : 150)).until(() -> db.queryForObject(
                "select status from it_deployment.release_groups where id=?", String.class, group)
                .matches("BUILD_SUCCEEDED|BUILD_FAILED|FAILED"));
        var built = json.readTree(client.send(get, HttpResponse.BodyHandlers.ofString()).body()).required("data");
        if (SELF) {
            assertEquals(COMMIT, draft.at("/proposal/draft/source/commitHash").asText());
            System.out.println("Self snapshot " + draft.at("/proposal/draft/source/sourceSnapshotId") + " group " + group);
            for (var row : db.queryForList("""
                    select d.service_key, j.id, j.attempt, j.started_at, j.finished_at, j.status,
                           j.error_code, j.image_digest, j.command::jsonb->'buildPlan'->>'appRoot' as root,
                           j.command::jsonb->'buildPlan'->>'buildContext' as context
                    from it_deployment.deployments d join build_jobs j on j.id=d.build_job_id
                    where d.release_group_id=? order by d.service_key
                    """, group)) System.out.println("Self job " + row);
        }
        assertEquals("BUILD_SUCCEEDED", built.path("status").asText(), built.path("children").toString());
        var jobs = db.queryForList("""
                select d.service_key,d.image_repository,d.image_tag,d.image_digest,j.id,
                       j.started_at,j.finished_at,a.created_at from it_deployment.deployments d
                join it_deployment.release_build_attempts a on a.job_id=d.build_job_id
                join build_jobs j on j.id=a.job_id and j.image_digest=a.image_digest
                where d.release_group_id=? and d.image_digest=a.image_digest and a.manifest_version=1
                order by d.service_key
                """, group);
        assertEquals(selected, jobs.stream().map(row -> row.get("service_key")).toList());
        assertEquals(count, db.queryForObject("""
                select count(*) from build_jobs j join it_deployment.deployments d on d.id=j.deployment_id
                where d.release_group_id=?
                """, Integer.class, group));
        assertEquals(count, db.queryForObject("""
                select count(*) from build_outbox o join it_deployment.deployments d on d.build_job_id=o.job_id
                join it_deployment.deployment_inbox_events i on i.event_id=o.event_id
                where d.release_group_id=? and o.topic='group.build.events' and i.outcome='APPLIED'
                and i.event_type='BuildCompletedEvent' and i.consumer_name='release-build-results'
                """, Integer.class, group));
        var first = jobs.get(0);
        var second = jobs.get(1);
        var start1 = (java.sql.Timestamp) first.get("started_at");
        var start2 = (java.sql.Timestamp) second.get("started_at");
        var end1 = (java.sql.Timestamp) first.get("finished_at");
        var end2 = (java.sql.Timestamp) second.get("finished_at");
        assertTrue(start1.before(end2) && start2.before(end1), "First two builds must overlap");
        if (selected.contains("app-3")) {
            var third = (java.sql.Timestamp) jobs.get(2).get("created_at");
            assertFalse(third.before(end1), "Image consumer reserved before producer completed");
        }
        assertEquals(count, built.at("/statusCounts/BUILD_SUCCEEDED").asInt());
        var digests = new java.util.HashSet<String>();
        for (var row : jobs) {
            String repository = "localhost:" + registry.getMappedPort(5000) + "/source2deploy/" + project
                    + "/" + row.get("service_key");
            assertEquals(repository, row.get("image_repository"));
            String tag = "sha-" + COMMIT.substring(0, 12) + "-job-" + row.get("id");
            assertEquals(tag, row.get("image_tag"));
            String manifest = "http://" + repository.replace("/source2deploy/", "/v2/source2deploy/") + "/manifests/" + tag;
            var verified = client.send(HttpRequest.newBuilder(URI.create(manifest))
                    .header("Accept", "application/vnd.oci.image.manifest.v1+json").build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, verified.statusCode());
            String digest = "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(verified.body()));
            assertEquals(row.get("image_digest"), digest);
            if (SELF) {
                var pinned = client.send(HttpRequest.newBuilder(URI.create(
                        manifest.substring(0, manifest.lastIndexOf('/') + 1) + digest))
                        .header("Accept", "application/vnd.oci.image.manifest.v1+json").build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, pinned.statusCode());
                assertArrayEquals(verified.body(), pinned.body());
                continue;
            }
            assertTrue(digests.add(digest));
            checkHttp((UUID) row.get("id"), repository, digest, (String) row.get("service_key"));
            if ("app-3".equals(row.get("service_key"))) {
                String blob = json.readTree(verified.body()).at("/config/digest").asText();
                var config = client.send(HttpRequest.newBuilder(URI.create(
                        manifest.substring(0, manifest.indexOf("/manifests/")) + "/blobs/" + blob)).build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, config.statusCode());
                assertEquals(first.get("image_repository") + "@" + first.get("image_digest"),
                        json.readTree(config.body()).at("/config/Labels/base").asText());
            }
        }
        assertEquals(0, db.queryForObject("""
                select count(*) from it_deployment.deployment_outbox_events o
                join it_deployment.deployments d on d.id=o.deployment_id
                where d.release_group_id=? and o.topic in ('infrastructure.events','group.infrastructure.events')
                """, Integer.class, group));
        await().atMost(Duration.ofSeconds(30)).until(() -> db.queryForObject("""
                select count(distinct deployment_id) from it_monitoring.deployment_logs
                where source_service='ReleaseBuild' and message like ?
                """, Integer.class, "group=" + group + " service=% attempt=1 % status=BUILD_SUCCEEDED %") == count);
        System.out.println("Workflow release-group " + selected + (SELF ? " verified by digest" : " verified by digest and HTTP") + ", concurrency 2, logs OK");
    }

    private static HttpRequest groupRequest(String path, String key, String body) {
        return HttpRequest.newBuilder(URI.create(path))
                .header("Content-Type", "application/json")
                .header("X-S2D-Gateway-Key", "e".repeat(64))
                .header("X-S2D-User-Subject", "fixture")
                .header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
    }

    @Test
    void existingDockerfile() throws Exception {
        submit(
                Map.of(
                        "docker/Dockerfile",
                        "FROM python:3.12-alpine\n"
                                + "COPY index.html .\n"
                                + "CMD [\"python\",\"-m\",\"http.server\",\"8080\"]\n",
                        "index.html",
                        "s2d-ready"),
                null,
                "docker",
                false);
        runAndCheck();
        for (String url : List.of("/api/v1/builds/", "/api/v1/registry/images/")) {
            api.perform(
                            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                    url + job))
                    .andExpect(
                            org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                    .status()
                                    .isForbidden());
            api.perform(
                            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                            url + job)
                                    .header("X-S2D-Gateway-Key", "e".repeat(64))
                                    .header("X-S2D-User-Subject", "other"))
                    .andExpect(
                            org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                    .status()
                                    .isForbidden());
            api.perform(
                            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                            url + job)
                                    .header("X-S2D-Gateway-Key", "e".repeat(64))
                                    .header("X-S2D-User-Subject", "fixture"))
                    .andExpect(
                            org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                    .status()
                                    .isOk())
                    .andExpect(
                            org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                    .jsonPath("$.data.imageDigest")
                                    .isNotEmpty());
            api.perform(
                            org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                            url + UUID.randomUUID())
                                    .header("X-S2D-Gateway-Key", "e".repeat(64))
                                    .header("X-S2D-User-Subject", "fixture"))
                    .andExpect(
                            org.springframework.test.web.servlet.result.MockMvcResultMatchers
                                    .status()
                                    .isNotFound());
        }
    }

    @Test
    void checksumFailure() throws Exception {
        submit(Map.of("docker/Dockerfile", "FROM scratch"), null, "docker", true);
        assertEquals(
                "SNAPSHOT_CHECKSUM_MISMATCH",
                db.queryForObject(
                        "select error_code from build_jobs where id=?", String.class, job));
        assertEquals(
                0,
                db.queryForObject(
                        "select count(*) from container_images where id=?", Integer.class, job));
    }

    @Test
    void cancellationBeforeScheduling() throws Exception {
        var cancel = new BuildCancelRequestedEvent(job, deployment, stage);
        kafka.send(
                        KafkaTopics.BUILD_EVENTS,
                        deployment.toString(),
                        DomainEvent.of("BuildCancelRequestedEvent", deployment, deployment, cancel))
                .get(20, TimeUnit.SECONDS);
        submit(Map.of("docker/Dockerfile", "FROM scratch"), null, "docker", false);
        assertEquals(
                "CANCELLED",
                db.queryForObject("select status from build_jobs where id=?", String.class, job));
        assertEquals(
                0,
                db.queryForObject(
                        "select count(*) from container_images where id=?", Integer.class, job));
    }

    @Test
    void invalidDockerfileFails() throws Exception {
        submit(Map.of("docker/Dockerfile", "NOT_A_DOCKERFILE"), null, "docker", false);
        assertEquals(
                "DOCKER_BUILD_FAILED",
                db.queryForObject(
                        "select error_code from build_jobs where id=?", String.class, job));
    }

    @Test
    void generatedNode() throws Exception {
        submit(
                Map.of(
                        "package.json",
                        "{\"name\":\"web\",\"version\":\"1.0.0\",\"scripts\":{\"start\":\"node"
                                + " app.js\"}}",
                        "package-lock.json",
                        "{\"name\":\"web\",\"version\":\"1.0.0\",\"lockfileVersion\":3,\"packages\":{}}",
                        "app.js",
                        "require('http').createServer((req,res)=>res.end('s2d-ready')).listen(8080)"),
                new BuildConfigurationDto("node:22-alpine", "npm ci", "npm start", 8080, Map.of()),
                "npm",
                false);
        runAndCheck();
    }

    @Test
    void generatedPython() throws Exception {
        submit(
                Map.of("index.html", "s2d-ready", "requirements.txt", ""),
                new BuildConfigurationDto(
                        "python:3.12-slim",
                        "pip install --no-cache-dir -r requirements.txt",
                        "python -m http.server 8080",
                        8080,
                        Map.of()),
                "pip",
                false);
        runAndCheck();
    }

    @Test
    void generatedJava() throws Exception {
        submit(
                Map.of(
                        "pom.xml",
                        """
<project>
    <modelVersion>4.0.0</modelVersion>
    <groupId>test</groupId><artifactId>ready</artifactId><version>1</version>
    <properties><maven.compiler.release>21</maven.compiler.release></properties>
    <build><plugins>
        <plugin>
            <artifactId>maven-compiler-plugin</artifactId><version>3.13.0</version>
        </plugin>
        <plugin>
            <artifactId>maven-jar-plugin</artifactId><version>3.4.1</version>
            <configuration><archive><manifest>
                <mainClass>Main</mainClass>
            </manifest></archive></configuration>
        </plugin>
    </plugins></build>
</project>
""",
                        "src/main/java/Main.java",
                        """
public class Main {
  public static void main(String[] args) throws Exception {
    var s = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress(8080),0);
    s.createContext("/",e->{e.sendResponseHeaders(200,9);e.getResponseBody().write("s2d-ready".getBytes());e.close();});
    s.start();
  }
}
"""),
                new BuildConfigurationDto(
                        "eclipse-temurin:21-jre-alpine",
                        "mvn -B -DskipTests package",
                        "java -jar target/*.jar",
                        8080,
                        Map.of()),
                "maven",
                false);
        runAndCheck();
    }
}
