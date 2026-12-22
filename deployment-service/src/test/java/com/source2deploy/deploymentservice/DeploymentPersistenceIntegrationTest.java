package com.source2deploy.deploymentservice;

import com.source2deploy.deploymentservice.application.dto.DeploymentDto;
import com.source2deploy.deploymentservice.application.port.output.DeploymentOutboxPort;
import com.source2deploy.deploymentservice.domain.model.Deployment;
import com.source2deploy.deploymentservice.domain.model.DeploymentStage;
import com.source2deploy.deploymentservice.domain.model.DeploymentStatus;
import com.source2deploy.deploymentservice.domain.repository.DeploymentRepository;
import com.source2deploy.deploymentservice.infrastructure.messaging.producer.DeploymentOutboxPublisher;
import com.source2deploy.deploymentservice.infrastructure.persistence.entity.DeploymentOutboxEventJpaEntity;
import com.source2deploy.deploymentservice.infrastructure.persistence.repository.SpringDataDeploymentOutboxRepository;
import com.source2deploy.security.GatewayHop;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers(disabledWithoutDocker = true)
@org.springframework.test.annotation.DirtiesContext
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "spring.task.scheduling.enabled=false"
})
@AutoConfigureMockMvc
class DeploymentPersistenceIntegrationTest {

    private static final String TEST_GATEWAY_KEY = "b".repeat(64);
    private static Path gatewayKeyFile;

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("deployment_db")
            .withUsername("postgres")
            .withPassword("postgres");

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) throws Exception {
        gatewayKeyFile = Files.createTempFile("deploy-gw-key-", ".key");
        Files.writeString(gatewayKeyFile, TEST_GATEWAY_KEY);
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("security.gateway.key-file", () -> gatewayKeyFile.toAbsolutePath().toString());
    }

    @MockBean
    private KafkaTemplate<String, Object> kafkaTemplate;

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DeploymentRepository deploymentRepository;

    @Autowired
    private SpringDataDeploymentOutboxRepository outboxRepository;

    @Autowired
    private DeploymentOutboxPublisher outboxPublisher;

    @Test
    void shouldCreateReplayConflictAndPublishOutboxWithSecretRedactionOnPostgres() throws Exception {
        UUID projectId = UUID.randomUUID();
        String secretValue = "RAW_DB_PASSWORD_XYZ_789";
        String body = """
                {
                  "projectId": "%s",
                  "repositoryUrl": "https://github.com/source2deploy/demo.git",
                  "branch": "main",
                  "environment": "staging",
                  "environmentVariables": { "DB_PASS": "%s" }
                }
                """.formatted(projectId, secretValue);

        // 1. Create -> 201
        String createdJson = mockMvc.perform(post("/api/v1/deployments")
                        .header(GatewayHop.KEY_HEADER, TEST_GATEWAY_KEY)
                        .header("Idempotency-Key", "idem-pg-1")
                        .header("X-User-Id", "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.status").value("FETCHING_SOURCE"))
                .andExpect(jsonPath("$.data.environment").value("staging"))
                .andReturn().getResponse().getContentAsString();

        assertFalse(createdJson.contains(secretValue));

        // 2. Replay same Idempotency-Key & payload -> 200
        mockMvc.perform(post("/api/v1/deployments")
                        .header(GatewayHop.KEY_HEADER, TEST_GATEWAY_KEY)
                        .header("Idempotency-Key", "idem-pg-1")
                        .header("X-User-Id", "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("FETCHING_SOURCE"));

        // 3. Different payload with same Idempotency-Key -> 409
        String differentBody = """
                {
                  "projectId": "%s",
                  "repositoryUrl": "https://github.com/source2deploy/demo.git",
                  "branch": "develop",
                  "environment": "staging"
                }
                """.formatted(projectId);
        mockMvc.perform(post("/api/v1/deployments")
                        .header(GatewayHop.KEY_HEADER, TEST_GATEWAY_KEY)
                        .header("Idempotency-Key", "idem-pg-1")
                        .header("X-User-Id", "alice")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(differentBody))
                .andExpect(status().isConflict());

        // 4. Verify outbox payloads in DB never contain raw secret
        List<DeploymentOutboxEventJpaEntity> outboxRows = outboxRepository.findAll();
        assertFalse(outboxRows.isEmpty());
        for (DeploymentOutboxEventJpaEntity row : outboxRows) {
            assertFalse(row.getPayload().contains(secretValue));
        }

        // 5. Outbox publisher claims & publishes when Kafka acks
        when(kafkaTemplate.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.completedFuture(null));
        int published = outboxPublisher.claimAndPublishBatch();
        assertTrue(published >= 2);

        // 6. Verify 404 on unknown deployment ID
        mockMvc.perform(get("/api/v1/deployments/" + UUID.randomUUID())
                        .header(GatewayHop.KEY_HEADER, TEST_GATEWAY_KEY))
                .andExpect(status().isNotFound());
    }
}
