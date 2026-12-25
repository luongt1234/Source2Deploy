package com.source2deploy.buildservice;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.analysis.*;
import com.source2deploy.event.build.*;

import org.apache.commons.compress.archivers.tar.*;
import org.junit.jupiter.api.*;
import software.amazon.awssdk.core.sync.RequestBody;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

class BuildPipelineIT extends PipelineEnvironment {
    void submit(Map<String, String> files, BuildConfigurationDto cfg, String tool, boolean corrupt)
            throws Exception {
        submit(files, cfg, tool, corrupt, 240);
    }

    void submit(Map<String, String> files, BuildConfigurationDto cfg, String tool, boolean corrupt,
                int deadlineSeconds) throws Exception {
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
                        Instant.now().plusSeconds(deadlineSeconds),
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
        new RegistryImageVerifier(tmp).checkHttp(job, repo, (String) row.get("image_digest"), "s2d-ready");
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
            ProcessBuilder coordinator = null;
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
                // The two-CPU test JVM must run all Kafka listeners and serve HTTP concurrently.
                if ("deployment".equals(service)) args.add("-Djdk.virtualThreadScheduler.parallelism=16");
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
                    coordinator = proc;
                    worker = new ProcessBuilder("java", "-XX:ActiveProcessorCount=2", "-Xmx256m",
                            "-Djava.io.tmpdir=" + tmp.toAbsolutePath(), "-jar", "target/build-service-1.0.0-SNAPSHOT.jar")
                            .redirectErrorStream(true).redirectOutput(logs.resolve("worker.log").toFile());
                    worker.environment().putAll(env);
                    worker.environment().putAll(Map.of("SERVER_PORT","0","SPRING_DATASOURCE_URL", pg.getJdbcUrl(),
                            "BUILD_MODE","local","BUILD_LEASE_SECONDS","10","SPRING_KAFKA_LISTENER_AUTO_STARTUP","false"));
                }
                processes.add(proc.start());
            }
            var groups = new ReleaseGroupScenarios(db, kafka, new RegistryImageVerifier(tmp));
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
                if (INCREMENTAL) {
                    groups.incremental(client,host,Objects.requireNonNull(coordinator),Objects.requireNonNull(worker),processes);
                } else if (PUBLICATION) {
                    var group = groups.approveGroup(client, host, List.of("app-6"), Map.of());
                    new PublicationRecovery(db, tmp, Objects.requireNonNull(worker), processes).exercise(group.id());
                } else groups.recovery(client, host, Objects.requireNonNull(worker), processes);
                return;
            }
            if (SELF) {
                db.update("insert into it_deployment.release_project_grants values (?, 'dev', 'fixture', ?)",
                        GROUP_PROJECT, "https://github.com/example/fixture.git");
                groups.verifyReleaseGroup(client, host, List.of("analyzer-service", "auth-service", "build-service",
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
            groups.verifyReleaseGroup(client, host, List.of("app-6", "app-7"), Map.of());
            groups.verifyReleaseGroup(client, host, List.of("app-1", "app-2", "app-3"),
                    Map.of("app-3", Map.of("imageInputs", Map.of("S2D_IMAGE_BASE", "app-1"))));
        } finally {
            for (Process p : processes) p.destroy();
            for (Process p : processes) if (!p.waitFor(5, TimeUnit.SECONDS)) p.destroyForcibly();
        }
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
    void workerDeadlineExpiresDuringBuildWithoutDatabaseEdits() throws Exception {
        submit(Map.of("docker/Dockerfile", "FROM alpine\nRUN echo " + job + " && sleep 90\n"),
                null, "docker", false, 12);
        var result = db.queryForMap("select status,error_code,build_logs from build_jobs where id=?", job);
        assertEquals("FAILED", result.get("status"));
        assertEquals("BUILD_TIMEOUT", result.get("error_code"));
        assertTrue(result.get("build_logs").toString().contains("BUILDING_IMAGE"));
        assertEquals(0, db.queryForObject("select count(*) from container_images where build_job_id=?", Integer.class, job));
        assertEquals(0, db.queryForObject("select count(*) from build_jobs where id=? and claim_token is not null", Integer.class, job));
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
