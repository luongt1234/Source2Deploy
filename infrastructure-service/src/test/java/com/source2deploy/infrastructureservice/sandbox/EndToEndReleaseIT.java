package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import java.io.IOException;
import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Full end-to-end integration test across all 8 packaged backend services:
 * Gateway (RS256 JWT + Hop key) -> Deployment -> Source (PipelineSource) -> Analyzer
 * -> Build (isolated BuildKit + Trivy + Ed25519 + Zot ACL) -> Infrastructure (Docker + Vault + HAProxy)
 * -> Deploy (readiness rollout) -> Monitoring & Runtime API through Gateway.
 *
 * Requires packaged JARs (`mvn verify`), Docker with BuildKit rootless + HAProxy + Zot + Vault + Alpine,
 * and a fresh Trivy DB volume (`BUILD_TRIVY_CACHE`, default `s2d-trivy-db`).
 */
@Testcontainers
class EndToEndReleaseIT {
    private static final String ZOT = "ghcr.io/project-zot/zot-linux-amd64:v2.1.14@sha256:a3cf7831fa2f14e8711973c517d84a38b390e11b465cc301bdd2817b078f498a";
    private static final String COMMIT = "e".repeat(40);
    private static final String ISSUER = "https://e2e-issuer.example.test";
    private static final String REPO_URL = "https://github.com/example/e2e-fixture.git";

    @Container
    static final PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static final KafkaContainer broker = new KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.6.1"));

    @Container
    static final GenericContainer<?> minio = new GenericContainer<>("bitnamilegacy/minio:latest")
            .withEnv("MINIO_ROOT_USER", "e2etest")
            .withEnv("MINIO_ROOT_PASSWORD", "e2etest123")
            .withEnv("MINIO_DEFAULT_BUCKETS", "snapshots")
            .withExposedPorts(9000)
            .waitingFor(Wait.forHttp("/minio/health/live").forPort(9000));

    @Container
    static final VaultFixture vault = new VaultFixture();

    private final ObjectMapper json = new ObjectMapper();
    private final DockerCli docker = new DockerCli(json);

    @Test
    void fullPipelineFromGatewayJwtToRunningDockerAndRuntimeMetrics(@TempDir Path root) throws Exception {
        UUID project = UUID.randomUUID();
        UUID secretVersion = UUID.randomUUID();
        String trivyCache = System.getenv().getOrDefault("BUILD_TRIVY_CACHE", "s2d-trivy-db");

        // 1. Extract BusyBox + musl loader once for offline FROM scratch fixture
        Path rootfs = Files.createDirectory(root.resolve("rootfs"));
        extractRootfs(rootfs);

        // 2. Start Zot registry with per-project ACL (builder=read,create; reader=read)
        String zotPassword = UUID.randomUUID().toString();
        String zotHash = new BCryptPasswordEncoder().encode(zotPassword);
        String zotConfig = """
                {"distSpecVersion":"1.1.0","storage":{"rootDirectory":"/tmp/zot","gc":false},
                 "http":{"address":"0.0.0.0","port":"5000","auth":{"htpasswd":{"path":"/etc/zot/users"}},
                 "accessControl":{"repositories":{"source2deploy/%s/**":{"policies":[
                    {"users":["builder"],"actions":["read","create"]},
                    {"users":["reader"],"actions":["read"]}]}}}}}
                """.formatted(project);

        // 3. Generate RSA key for Gateway JWT + JWKS loopback server, and Ed25519 keypair for image signing
        KeyPair rsa = rsaKeyPair();
        HttpServer jwksServer = startJwksServer((RSAPublicKey) rsa.getPublic());

        KeyPair ed25519 = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Path buildSigningDir = Files.createDirectory(root.resolve("build-signing"));
        Path infraTrustDir = Files.createDirectory(root.resolve("infra-trust"));
        Path evidenceDir = Files.createDirectory(root.resolve("evidence"));
        Files.write(buildSigningDir.resolve(project + ".pk8"), ed25519.getPrivate().getEncoded());
        Files.writeString(buildSigningDir.resolve(project + ".basic"), "builder:" + zotPassword);
        Files.write(infraTrustDir.resolve(project + ".pub"), ed25519.getPublic().getEncoded());
        Files.writeString(infraTrustDir.resolve(project + ".basic"), "reader:" + zotPassword);

        // 4. Provision Vault KV v2 secret for api service
        var vaultStore = vault.setup(root, project);
        vaultStore.copyAndVerify(
                new VaultSecrets.Ref(project, "test", "api", "TOKEN", secretVersion),
                "e2e-vault-token".getBytes(StandardCharsets.UTF_8),
                root.resolve("writer.token"));

        // 5. Prepare gateway hop keys and dedicated ports
        Path gwKeyDir = Files.createDirectory(root.resolve("gw-keys"));
        Map<String, Path> serviceKeyFiles = new LinkedHashMap<>();
        for (String svc : List.of("deployment-service", "source-service", "analyzer-service",
                "build-service", "infrastructure-service", "deploy-service", "monitoring-service", "auth-user-api")) {
            Path keyFile = Files.createDirectory(gwKeyDir.resolve(svc)).resolve("key");
            Files.writeString(keyFile, UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", ""));
            serviceKeyFiles.put(svc, keyFile);
        }

        int gatewayPort = freePort();
        int deploymentPort = freePort();
        Path logsDir = Files.createDirectories(Path.of("target", "e2e-logs").toAbsolutePath());
        var db = new JdbcTemplate(new DriverManagerDataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword()));
        var processes = new ArrayList<Process>();
        String scope = "s2d-" + UUID.nameUUIDFromBytes((project + "/test").getBytes(StandardCharsets.UTF_8));
        var pulledImages = new ArrayList<String>();
        Path dockerConfigDir = Files.createDirectory(root.resolve("docker-cfg"));

        try (var zot = new GenericContainer<>(ZOT).withExposedPorts(5000)
                .withCopyToContainer(Transferable.of(zotConfig), "/etc/zot/config.json")
                .withCopyToContainer(Transferable.of("builder:" + zotHash + "\nreader:" + zotHash + "\n"), "/etc/zot/users")
                .waitingFor(Wait.forHttp("/v2/").forStatusCodeMatching(s -> s == 200 || s == 401))) {
            zot.start();
            String zotAuthority = "localhost:" + zot.getMappedPort(5000);
            String zotUrl = "http://" + zotAuthority;
            String pin = project + "@" + COMMIT;
            String engineId = docker.run("info", "--format", "{{.ID}}");

            for (String svc : List.of("deployment", "source", "analyzer", "build", "infrastructure", "deploy", "monitoring")) {
                db.execute("create schema e2e_" + svc);
            }

            // Launch all 7 backend services + gateway-service from packaged JARs
            processes.add(startService("deployment", "e2e_deployment", deploymentPort, serviceKeyFiles.get("deployment-service"),
                    logsDir, Map.of(
                            "BUILD_REGISTRY", zotUrl,
                            "BUILD_REGISTRY_TRUST_DIR", infraTrustDir.toString(),
                            "RELEASE_BUILD_TRUSTED_SOURCE", pin,
                            "RELEASE_BUILD_CAPACITY", "4",
                            "RELEASE_ROLLOUT_ENABLED", "true",
                            "DEPLOYMENT_OUTBOX_POLL_MS", "200"), false));

            processes.add(startService("source", "e2e_source", 0, serviceKeyFiles.get("source-service"),
                    logsDir, Map.of(
                            "S2D_E2E_ROOTFS_DIR", rootfs.toString(),
                            "STORAGE_S3_ENDPOINT", "http://localhost:" + minio.getMappedPort(9000),
                            "STORAGE_S3_ACCESS_KEY", "e2etest",
                            "STORAGE_S3_SECRET_KEY", "e2etest123",
                            "STORAGE_S3_BUCKET", "snapshots",
                            "SOURCE_OUTBOX_POLL_MS", "200"), true));

            processes.add(startService("analyzer", "e2e_analyzer", 0, serviceKeyFiles.get("analyzer-service"),
                    logsDir, Map.of(
                            "STORAGE_S3_ENDPOINT", "http://localhost:" + minio.getMappedPort(9000),
                            "STORAGE_S3_ACCESS_KEY", "e2etest",
                            "STORAGE_S3_SECRET_KEY", "e2etest123",
                            "STORAGE_S3_BUCKET", "snapshots"), false));

            processes.add(startService("build", "e2e_build", 0, serviceKeyFiles.get("build-service"),
                    logsDir, Map.ofEntries(
                            Map.entry("BUILD_MODE", "isolated"),
                            Map.entry("BUILD_REGISTRY", zotUrl),
                            Map.entry("BUILD_SIGNING_DIR", buildSigningDir.toString()),
                            Map.entry("BUILD_EVIDENCE_DIR", evidenceDir.toString()),
                            Map.entry("BUILD_TRIVY_CACHE", trivyCache),
                            Map.entry("BUILD_WORKER_CONCURRENCY", "2"),
                            Map.entry("BUILD_POLL_MS", "200"),
                            Map.entry("BUILD_OUTBOX_MS", "200"),
                            Map.entry("RELEASE_BUILD_TRUSTED_SOURCE", pin),
                            Map.entry("STORAGE_S3_ENDPOINT", "http://localhost:" + minio.getMappedPort(9000)),
                            Map.entry("STORAGE_S3_ACCESS_KEY", "e2etest"),
                            Map.entry("STORAGE_S3_SECRET_KEY", "e2etest123"),
                            Map.entry("STORAGE_S3_BUCKET", "snapshots")), false));

            processes.add(startService("infrastructure", "e2e_infrastructure", 0, serviceKeyFiles.get("infrastructure-service"),
                    logsDir, Map.of(
                            "RELEASE_SANDBOX_ENABLED", "true",
                            "RELEASE_SANDBOX_REGISTRY", zotAuthority + "/source2deploy",
                            "RELEASE_SANDBOX_REGISTRY_SCHEME", "http",
                            "RELEASE_SANDBOX_TRUST_DIR", infraTrustDir.toString(),
                            "RELEASE_SANDBOX_EVIDENCE_DIR", evidenceDir.toString(),
                            "RELEASE_SANDBOX_VAULT_URL", vault.endpoint(),
                            "RELEASE_SANDBOX_VAULT_READERS", root.resolve("readers").toString(),
                            "RELEASE_SANDBOX_SAMPLE_SECONDS", "3"), false));

            processes.add(startService("deploy", "e2e_deploy", 0, serviceKeyFiles.get("deploy-service"),
                    logsDir, Map.of(
                            "RELEASE_ROLLOUT_WORKER_ENABLED", "true",
                            "SPRING_KAFKA_CONSUMER_PROPERTIES_SESSION_TIMEOUT_MS", "12000"), false));

            processes.add(startService("monitoring", "e2e_monitoring", 0, serviceKeyFiles.get("monitoring-service"),
                    logsDir, Map.of(), false));

            processes.add(startGateway(gatewayPort, deploymentPort, gwKeyDir, jwksServer.getAddress().getPort(), logsDir));

            // Wait for Flyway tables across schemas & Gateway / Deployment readiness
            var http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();
            String gatewayUrl = "http://127.0.0.1:" + gatewayPort;
            Awaitility.await().atMost(Duration.ofSeconds(120)).until(() -> {
                assertTrue(processes.stream().allMatch(Process::isAlive), "A service exited early; inspect " + logsDir);
                boolean schemasReady = Boolean.TRUE.equals(db.queryForObject("""
                        select to_regclass('e2e_deployment.release_project_grants') is not null
                           and to_regclass('e2e_infrastructure.sandbox_nodes') is not null
                           and to_regclass('e2e_deploy.rollout_projects') is not null
                           and to_regclass('e2e_monitoring.deployment_logs') is not null
                           and to_regclass('e2e_build.build_jobs') is not null
                           and to_regclass('e2e_source.sources') is not null
                           and to_regclass('e2e_analyzer.analysis_jobs') is not null
                        """, Boolean.class));
                if (!schemasReady) return false;
                try {
                    return http.send(HttpRequest.newBuilder(URI.create(gatewayUrl + "/actuator/health")).build(),
                            HttpResponse.BodyHandlers.discarding()).statusCode() == 200
                            && http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + deploymentPort + "/actuator/health")).build(),
                            HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
                } catch (IOException ex) {
                    return false;
                }
            });

            // Seed operator-controlled project grants, sandbox node/services/secrets, and rollout toggle
            db.update("insert into e2e_deployment.release_project_grants values (?, 'test', 'e2e-user', ?)", project, REPO_URL);
            db.update("insert into e2e_infrastructure.sandbox_nodes values (?, true, 8192, 8000)", engineId);
            db.update("insert into e2e_infrastructure.sandbox_cluster_members values (?, 'test', ?)", project, engineId);
            db.update("""
                    insert into e2e_infrastructure.sandbox_services values
                    (?, 'test', 'api', 8080, true, 10001, 128, 250, true, null, null),
                    (?, 'test', 'worker', 8080, false, 10002, 128, 250, true, null, null)
                    """, project, project);
            db.update("insert into e2e_infrastructure.sandbox_secret_versions values (?, ?, 'test', 'api', 'TOKEN', true)",
                    secretVersion, project);
            db.update("insert into e2e_deploy.rollout_projects values (?, 'test', true)", project);

            // 6. Verify Gateway JWT & RBAC enforcement before creating the release group
            String readToken = signJwt(rsa, "e2e-user", "deployment:read", List.of("USER"), List.of("deployment:read"));
            String createToken = signJwt(rsa, "e2e-user", "deployment:create deployment:read",
                    List.of("USER"), List.of("deployment:create", "deployment:read"));
            String createBody = json.writeValueAsString(Map.of(
                    "projectId", project,
                    "branch", "e2e-rollout",
                    "repositoryUrl", REPO_URL,
                    "environment", "test"));

            assertEquals(401, http.send(HttpRequest.newBuilder(URI.create(gatewayUrl + "/api/v1/release-groups"))
                    .header("Content-Type", "application/json")
                    .header("Idempotency-Key", "e2e-unauth")
                    .POST(HttpRequest.BodyPublishers.ofString(createBody)).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode());

            assertEquals(403, http.send(HttpRequest.newBuilder(URI.create(gatewayUrl + "/api/v1/release-groups"))
                    .header("Authorization", "Bearer " + readToken)
                    .header("Content-Type", "application/json")
                    .header("Idempotency-Key", "e2e-forbidden")
                    .POST(HttpRequest.BodyPublishers.ofString(createBody)).build(),
                    HttpResponse.BodyHandlers.discarding()).statusCode());

            // 7. Create Release Group via Gateway
            var createResp = http.send(HttpRequest.newBuilder(URI.create(gatewayUrl + "/api/v1/release-groups"))
                    .header("Authorization", "Bearer " + createToken)
                    .header("Content-Type", "application/json")
                    .header("Idempotency-Key", "e2e-create")
                    .POST(HttpRequest.BodyPublishers.ofString(createBody)).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(202, createResp.statusCode(), createResp.body());
            UUID groupId = UUID.fromString(json.readTree(createResp.body()).at("/data/id").asText());

            // 8. Wait for Analyzer manifest proposal (AWAITING_APPROVAL) via Gateway
            String groupUri = gatewayUrl + "/api/v1/release-groups/" + groupId;
            Awaitility.await().atMost(Duration.ofSeconds(60)).until(() -> {
                var r = http.send(HttpRequest.newBuilder(URI.create(groupUri))
                        .header("Authorization", "Bearer " + readToken).GET().build(), HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() != 200) return false;
                String status = json.readTree(r.body()).at("/data/status").asText();
                assertNotEquals("FAILED", status, r.body());
                return "AWAITING_APPROVAL".equals(status);
            });
            JsonNode draft = json.readTree(http.send(HttpRequest.newBuilder(URI.create(groupUri))
                    .header("Authorization", "Bearer " + readToken).GET().build(), HttpResponse.BodyHandlers.ofString()).body())
                    .required("data");
            assertEquals(2, draft.at("/proposal/draft/services").size(), draft.toString());

            // 9. Approve Release Group with rollout=true, Vault secret ref, readiness & readyAfter via Gateway
            String approveBody = json.writeValueAsString(Map.of(
                    "manifestVersion", 1,
                    "selectedServices", List.of("api", "worker"),
                    "failurePolicy", "ALL_OR_NOTHING",
                    "maxParallelBuilds", 2,
                    "rollout", true,
                    "overrides", Map.of(
                            "api", Map.of(
                                    "visibility", "PUBLIC",
                                    "readiness", Map.of("path", "/", "timeoutSeconds", 40),
                                    "readyAfter", List.of("worker"),
                                    "configRefs", Map.of("TOKEN", "s2d-secret://" + secretVersion + "/TOKEN")),
                            "worker", Map.of(
                                    "visibility", "INTERNAL",
                                    "readiness", Map.of("path", "/", "timeoutSeconds", 40)))));
            var approveResp = http.send(HttpRequest.newBuilder(URI.create(groupUri + "/approve"))
                    .header("Authorization", "Bearer " + createToken)
                    .header("Content-Type", "application/json")
                    .header("Idempotency-Key", "e2e-approve")
                    .POST(HttpRequest.BodyPublishers.ofString(approveBody)).build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(202, approveResp.statusCode(), approveResp.body());

            // 10. Wait for isolated BuildKit + Trivy + Ed25519 signing + Zot push to reach BUILD_SUCCEEDED
            Awaitility.await().atMost(Duration.ofSeconds(180)).until(() -> {
                var r = http.send(HttpRequest.newBuilder(URI.create(groupUri))
                        .header("Authorization", "Bearer " + readToken).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, r.statusCode(), r.body());
                String status = json.readTree(r.body()).at("/data/status").asText();
                assertNotEquals("BUILD_FAILED", status, r.body());
                return "BUILD_SUCCEEDED".equals(status);
            });

            JsonNode built = json.readTree(http.send(HttpRequest.newBuilder(URI.create(groupUri))
                    .header("Authorization", "Bearer " + readToken).GET().build(), HttpResponse.BodyHandlers.ofString()).body())
                    .required("data");
            assertEquals(2, built.path("children").size());

            // Verify Ed25519 evidence bundles were written and import verified OCI digests from Zot into host Docker Engine
            String readerAuth = "Basic " + Base64.getEncoder()
                    .encodeToString(("reader:" + zotPassword).getBytes(StandardCharsets.UTF_8));
            for (JsonNode child : built.path("children")) {
                String jobId = child.path("buildJobId").asText();
                String repo = child.path("imageRepository").asText();
                String digest = child.path("imageDigest").asText();
                String imageRef = repo + "@" + digest;
                assertTrue(Files.isRegularFile(evidenceDir.resolve(project.toString()).resolve(jobId + ".json")),
                        "Missing signed evidence for job " + jobId);
                importVerifiedOciFromZot(http, zotUrl, repo, digest, readerAuth,
                        dockerConfigDir.resolve(child.path("serviceKey").asText() + ".tar"));
                assertNotNull(docker.inspect("image", imageRef), "Imported image not addressable by digest: " + imageRef);
                pulledImages.add(repo + ":e2e");
            }
            // If sandbox worker already deferred next_attempt while images were being pulled, wake it immediately
            db.update("update e2e_infrastructure.sandbox_commands set next_attempt=now() where release_group_id=? and next_attempt > now()",
                    groupId);

            // 11. Wait for Sandbox preparation (Zot verify + Ed25519 + Vault + Docker) and Deploy rollout to reach HEALTHY
            Awaitility.await().atMost(Duration.ofSeconds(150)).until(() -> {
                var r = http.send(HttpRequest.newBuilder(URI.create(groupUri))
                        .header("Authorization", "Bearer " + readToken).GET().build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(200, r.statusCode(), r.body());
                var rollout = json.readTree(r.body()).at("/data/rollout");
                String phase = rollout.path("phase").asText("");
                assertFalse(List.of("ROLLED_BACK", "ROLLBACK_FAILED").contains(phase),
                        "Rollout failed: " + rollout);
                return "HEALTHY".equals(phase);
            });

            JsonNode healthy = json.readTree(http.send(HttpRequest.newBuilder(URI.create(groupUri))
                    .header("Authorization", "Bearer " + readToken).GET().build(), HttpResponse.BodyHandlers.ofString()).body())
                    .required("data");
            assertEquals(List.of("worker", "api"), List.of(
                    healthy.at("/rollout/startOrder/0").asText(),
                    healthy.at("/rollout/startOrder/1").asText()));
            assertEquals(2, db.queryForObject(
                    "select count(*) from e2e_infrastructure.sandbox_image_holds where protected_until='infinity'",
                    Integer.class));

            // 12. Call real HAProxy ingress: PUBLIC api returns Vault secret + internal DNS worker proof; INTERNAL worker returns 403
            int loopbackPort = db.queryForObject(
                    "select (result->'payload'->>'loopbackPort')::int from e2e_infrastructure.sandbox_commands where release_group_id=?",
                    Integer.class, groupId);
            String apiResponse = httpOverLoopback(loopbackPort, "api", 200);
            assertTrue(apiResponse.contains("api-ok|secret=ok|peer=worker-ok"),
                    "Expected Vault secret + worker DNS response via HAProxy, got: " + apiResponse);
            httpOverLoopback(loopbackPort, "worker", 403);

            // 13. Verify Runtime Monitoring API through Gateway (CPU, RAM, HAProxy ingress metrics, digest history)
            String runtimeUri = groupUri + "/runtime";
            Awaitility.await().atMost(Duration.ofSeconds(45)).until(() -> {
                var r = http.send(HttpRequest.newBuilder(URI.create(runtimeUri))
                        .header("Authorization", "Bearer " + readToken).GET().build(), HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() != 200) return false;
                var data = json.readTree(r.body()).path("data");
                var samples = data.path("samples");
                if (samples.isEmpty()) return false;
                boolean sawIngress = false;
                for (JsonNode s : samples) {
                    if (s.at("/services/api/ingress/requests").asLong(0) > 0) {
                        sawIngress = true;
                        break;
                    }
                }
                return sawIngress && !data.path("digestHistory").isEmpty();
            });

            JsonNode runtime = json.readTree(http.send(HttpRequest.newBuilder(URI.create(runtimeUri))
                    .header("Authorization", "Bearer " + readToken).GET().build(), HttpResponse.BodyHandlers.ofString()).body())
                    .required("data");
            assertEquals("HEALTHY", runtime.at("/digestHistory/0/phase").asText(), runtime.toString());
            assertTrue(runtime.at("/samples/0/services/api/memoryBytes").asLong(-1) >= 0);
            assertTrue(runtime.at("/samples/0/services/worker/memoryBytes").asLong(-1) >= 0);
            assertTrue(db.queryForObject("select count(*) from e2e_monitoring.deployment_logs", Integer.class) >= 2);
        } finally {
            for (var p : processes) {
                p.descendants().forEach(ProcessHandle::destroyForcibly);
                p.destroyForcibly();
                p.waitFor(10, TimeUnit.SECONDS);
            }
            jwksServer.stop(0);
            cleanupDocker(scope, pulledImages);
        }
    }

    private void extractRootfs(Path rootfs) throws Exception {
        String id = docker.run("create", "--pull=never", "python:3.12-alpine", "true");
        try {
            docker.run("cp", id + ":/bin/busybox", rootfs.resolve("busybox").toString());
            docker.run("cp", id + ":/lib/ld-musl-x86_64.so.1", rootfs.resolve("ld-musl-x86_64.so.1").toString());
        } finally {
            try { docker.run("rm", "-f", id); } catch (SandboxUnavailable ignored) {}
        }
    }

    private Process startService(String name, String schema, int port, Path gatewayKeyFile, Path logsDir,
                                 Map<String, String> extraEnv, boolean pipelineSource) throws IOException {
        Path target = Path.of("..", name + "-service", "target").toAbsolutePath().normalize();
        Path jar = target.resolve(name + "-service-1.0.0-SNAPSHOT.jar");
        assertTrue(Files.isRegularFile(jar), "Package all services first (`mvn verify`): missing " + jar);
        var args = new ArrayList<>(List.of("java", "-XX:ActiveProcessorCount=2", "-Xmx256m"));
        if ("deployment".equals(name)) args.add("-Djdk.virtualThreadScheduler.parallelism=16");
        if (pipelineSource) {
            args.addAll(List.of(
                    "-Dloader.path=" + target.resolve("test-classes"),
                    "-Dloader.main=com.source2deploy.fixtures.PipelineSource",
                    "-cp", jar.toString(),
                    "org.springframework.boot.loader.launch.PropertiesLauncher"));
        } else {
            args.addAll(List.of("-jar", jar.toString()));
        }
        var pb = new ProcessBuilder(args)
                .redirectErrorStream(true)
                .redirectOutput(logsDir.resolve(name + ".log").toFile());
        var env = pb.environment();
        env.put("SERVER_ADDRESS", "127.0.0.1");
        env.put("SERVER_PORT", Integer.toString(port));
        env.put("GATEWAY_KEY_FILE", gatewayKeyFile.toString());
        env.put("KAFKA_BOOTSTRAP_SERVERS", broker.getBootstrapServers());
        env.put("SPRING_DATASOURCE_URL", pg.getJdbcUrl() + (pg.getJdbcUrl().contains("?") ? "&" : "?") + "currentSchema=" + schema);
        env.put("SPRING_DATASOURCE_USERNAME", pg.getUsername());
        env.put("SPRING_DATASOURCE_PASSWORD", pg.getPassword());
        env.putAll(extraEnv);
        return pb.start();
    }

    private Process startGateway(int port, int deploymentPort, Path keyDir, int jwksPort, Path logsDir) throws IOException {
        Path jar = Path.of("..", "gateway-service", "target", "gateway-service-1.0.0-SNAPSHOT.jar").toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(jar), "Package gateway-service first: missing " + jar);
        var pb = new ProcessBuilder("java", "-XX:ActiveProcessorCount=2", "-Xmx256m", "-jar", jar.toString())
                .redirectErrorStream(true)
                .redirectOutput(logsDir.resolve("gateway.log").toFile());
        var env = pb.environment();
        env.put("SPRING_PROFILES_ACTIVE", "dev");
        env.put("SERVER_ADDRESS", "127.0.0.1");
        env.put("SERVER_PORT", Integer.toString(port));
        env.put("GATEWAY_KEY_DIRECTORY", keyDir.toString());
        env.put("DEPLOYMENT_SERVICE_URL", "http://127.0.0.1:" + deploymentPort);
        env.put("AUTH_ISSUER", ISSUER);
        env.put("AUTH_JWKS_URI", "http://127.0.0.1:" + jwksPort + "/jwks");
        return pb.start();
    }

    private void importVerifiedOciFromZot(HttpClient http, String zotUrl, String imageRepository, String digest,
                                          String readerAuth, Path tarFile) throws Exception {
        String repoPath = imageRepository.substring(imageRepository.indexOf('/') + 1);
        URI base = URI.create(zotUrl + "/v2/" + repoPath + "/");
        var manifestResp = http.send(HttpRequest.newBuilder(base.resolve("manifests/" + digest))
                .header("Authorization", readerAuth)
                .header("Accept", "application/vnd.oci.image.manifest.v1+json")
                .GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, manifestResp.statusCode(), "Zot manifest fetch failed");
        byte[] manifestBytes = manifestResp.body();
        assertEquals(digest, "sha256:" + HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(manifestBytes)));

        JsonNode spec = json.readTree(manifestBytes);
        var blobs = new LinkedHashSet<String>();
        blobs.add(spec.path("config").path("digest").asText());
        spec.path("layers").forEach(l -> blobs.add(l.path("digest").asText()));

        String refName = imageRepository + ":e2e";
        byte[] indexBytes = json.writeValueAsBytes(Map.of(
                "schemaVersion", 2,
                "mediaType", "application/vnd.oci.image.index.v1+json",
                "manifests", List.of(Map.of(
                        "mediaType", "application/vnd.oci.image.manifest.v1+json",
                        "digest", digest,
                        "size", manifestBytes.length,
                        "annotations", Map.of(
                                "io.containerd.image.name", refName,
                                "org.opencontainers.image.ref.name", refName)))));
        byte[] layoutBytes = "{\"imageLayoutVersion\":\"1.0.0\"}".getBytes(StandardCharsets.UTF_8);

        try (var tar = new TarArchiveOutputStream(Files.newOutputStream(tarFile))) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            putTarEntry(tar, "oci-layout", layoutBytes);
            putTarEntry(tar, "index.json", indexBytes);
            putTarEntry(tar, "blobs/sha256/" + digest.substring(7), manifestBytes);
            for (String sha : blobs) {
                var blobResp = http.send(HttpRequest.newBuilder(base.resolve("blobs/" + sha))
                        .header("Authorization", readerAuth).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, blobResp.statusCode(), "Zot blob fetch failed for " + sha);
                byte[] bytes = blobResp.body();
                assertEquals(sha, "sha256:" + HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(bytes)));
                putTarEntry(tar, "blobs/sha256/" + sha.substring(7), bytes);
            }
        }
        docker.run("load", "-i", tarFile.toString());
    }

    private static void putTarEntry(TarArchiveOutputStream tar, String name, byte[] data) throws IOException {
        var entry = new TarArchiveEntry(name);
        entry.setSize(data.length);
        tar.putArchiveEntry(entry);
        tar.write(data);
        tar.closeArchiveEntry();
    }

    private String httpOverLoopback(int port, String host, int expectedStatus) throws Exception {
        String last = null;
        for (int i = 0; i < 30; i++) {
            try (var socket = new Socket("127.0.0.1", port)) {
                socket.setSoTimeout(3000);
                socket.getOutputStream().write(("GET / HTTP/1.1\r\nHost: " + host + ".localhost:" + port
                        + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                last = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                if (last.startsWith("HTTP/1.1 " + expectedStatus + " ")) return last;
            } catch (IOException ex) {
                last = ex.getMessage();
            }
            Thread.sleep(500);
        }
        fail("Expected HTTP " + expectedStatus + " for " + host + ", got: " + last);
        return last;
    }

    private void cleanupDocker(String scope, List<String> pulledImages) {
        try {
            var ids = docker.run("ps", "-aq", "--filter", "label=s2d.scope=" + scope);
            if (!ids.isBlank()) {
                for (var id : ids.split("\\R")) {
                    if (!id.isBlank()) {
                        try { docker.run("rm", "-f", id.trim()); } catch (SandboxUnavailable ignored) {}
                    }
                }
            }
        } catch (SandboxUnavailable ignored) {}
        try {
            var vols = docker.run("volume", "ls", "-q", "--filter", "label=s2d.scope=" + scope);
            if (!vols.isBlank()) {
                for (var v : vols.split("\\R")) {
                    if (!v.isBlank()) {
                        try { docker.run("volume", "rm", "-f", v.trim()); } catch (SandboxUnavailable ignored) {}
                    }
                }
            }
        } catch (SandboxUnavailable ignored) {}
        try { docker.run("network", "rm", scope); } catch (SandboxUnavailable ignored) {}
        for (var img : pulledImages) {
            try { docker.run("image", "rm", "-f", img); } catch (SandboxUnavailable ignored) {}
        }
    }

    private static int freePort() throws IOException {
        try (var s = new ServerSocket(0)) {
            return s.getLocalPort();
        }
    }

    private static KeyPair rsaKeyPair() throws Exception {
        var gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        return gen.generateKeyPair();
    }

    private HttpServer startJwksServer(RSAPublicKey key) throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String n = base64UrlUnsigned(key.getModulus());
        String e = base64UrlUnsigned(key.getPublicExponent());
        byte[] jwks = json.writeValueAsBytes(Map.of("keys", List.of(Map.of(
                "kty", "RSA", "kid", "e2e-key", "use", "sig", "alg", "RS256", "n", n, "e", e))));
        server.createContext("/jwks", exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, jwks.length);
                exchange.getResponseBody().write(jwks);
            }
        });
        server.start();
        return server;
    }

    private String signJwt(KeyPair keyPair, String subject, String scope,
                           List<String> roles, List<String> permissions) throws Exception {
        var encoder = Base64.getUrlEncoder().withoutPadding();
        String header = encoder.encodeToString(json.writeValueAsBytes(
                Map.of("alg", "RS256", "typ", "JWT", "kid", "e2e-key")));
        long now = Instant.now().getEpochSecond();
        String payload = encoder.encodeToString(json.writeValueAsBytes(Map.of(
                "iss", ISSUER,
                "aud", List.of("source2deploy-api"),
                "sub", subject,
                "iat", now,
                "exp", now + 600,
                "token_use", "access",
                "scope", scope,
                "roles", roles,
                "permissions", permissions)));
        String signingInput = header + "." + payload;
        var sig = Signature.getInstance("SHA256withRSA");
        sig.initSign(keyPair.getPrivate());
        sig.update(signingInput.getBytes(StandardCharsets.US_ASCII));
        return signingInput + "." + encoder.encodeToString(sig.sign());
    }

    private static String base64UrlUnsigned(BigInteger value) {
        byte[] raw = value.toByteArray();
        if (raw.length > 1 && raw[0] == 0) {
            byte[] stripped = new byte[raw.length - 1];
            System.arraycopy(raw, 1, stripped, 0, stripped.length);
            raw = stripped;
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }
}
