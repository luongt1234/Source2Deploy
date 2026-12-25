package com.source2deploy.buildservice;

import org.junit.jupiter.api.BeforeEach;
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

import software.amazon.awssdk.services.s3.S3Client;
import java.io.IOException;
import java.util.UUID;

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
abstract class PipelineEnvironment {
    static final UUID GROUP_PROJECT = UUID.randomUUID();
    static final boolean PUBLICATION = Boolean.getBoolean("s2d.publication");
    static final boolean INCREMENTAL = Boolean.getBoolean("s2d.incremental");
    static final boolean RECOVERY = INCREMENTAL || PUBLICATION || Boolean.getBoolean("s2d.recovery");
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
        if (PUBLICATION) r.add("build.outbox-ms", () -> "3600000");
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

    @org.junit.jupiter.api.io.TempDir java.nio.file.Path tmp;
}
