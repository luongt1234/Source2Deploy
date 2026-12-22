package com.source2deploy.sourceservice;

import com.source2deploy.sourceservice.application.port.output.SourceEventPublisherPort;
import com.source2deploy.common.persistence.TransactionPort;
import com.source2deploy.sourceservice.domain.model.FetchStepName;
import com.source2deploy.sourceservice.domain.model.OutboxStatus;
import com.source2deploy.sourceservice.domain.model.SourceFetchStep;
import com.source2deploy.sourceservice.domain.model.SourceProvider;
import com.source2deploy.sourceservice.domain.model.SourceRepo;
import com.source2deploy.sourceservice.domain.model.SourceSnapshot;
import com.source2deploy.sourceservice.domain.model.SourceStatus;
import com.source2deploy.sourceservice.domain.model.SourceWebhookDelivery;
import com.source2deploy.sourceservice.domain.model.StorageType;
import com.source2deploy.sourceservice.domain.model.WebhookProcessingStatus;
import com.source2deploy.sourceservice.domain.repository.SourceRepoRepository;
import com.source2deploy.sourceservice.domain.repository.SourceRepository;
import com.source2deploy.sourceservice.domain.repository.SourceWebhookDeliveryRepository;
import com.source2deploy.sourceservice.infrastructure.persistence.repository.SpringDataOutboxEventRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration test xác thực Flyway V1 + V2, Hibernate ddl-auto=validate,
 * persistence adapters và atomic TransactionPort + Outbox trên PostgreSQL thật.
 */
@Testcontainers(disabledWithoutDocker = true)
@org.springframework.test.annotation.DirtiesContext
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "spring.task.scheduling.enabled=false"
})
class SourcePersistenceIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("source_db")
            .withUsername("postgres")
            .withPassword("postgres");

    @DynamicPropertySource
    static void registerPgProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @MockBean
    private KafkaTemplate<String, Object> kafkaTemplate;

    @Autowired
    private SourceRepoRepository sourceRepoRepository;

    @Autowired
    private SourceRepository sourceRepository;

    @Autowired
    private SourceWebhookDeliveryRepository webhookDeliveryRepository;

    @Autowired
    private SourceEventPublisherPort eventPublisherPort;

    @Autowired
    private TransactionPort transactionPort;

    @Autowired
    private SpringDataOutboxEventRepository outboxRepository;

    @Test
    void shouldPersistAllEntitiesAndOutboxAtomicallyWithFlywayV2() {
        UUID projectId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();

        SourceRepo repo = sourceRepoRepository.save(SourceRepo.register(
                projectId,
                SourceProvider.GITHUB,
                "https://github.com/source2deploy/demo-app.git",
                "main",
                null,
                true
        ));
        assertNotNull(repo.getId());

        SourceSnapshot snapshot = SourceSnapshot.create(
                repo.getId(),
                projectId,
                deploymentId,
                UUID.randomUUID(),
                SourceProvider.GITHUB,
                repo.getRepositoryUrl(),
                "main",
                null,
                null
        );
        SourceFetchStep step = SourceFetchStep.start(snapshot.getId(), FetchStepName.GIT_CLONE);
        step.succeed("Cloned OK");
        snapshot.addStep(step);
        snapshot.markReady(
                "abcdef123456",
                StorageType.S3,
                "s3://source2deploy-artifacts/projects/" + projectId + "/sources/" + snapshot.getId() + ".tar.gz",
                "sha256sum",
                1024L,
                Instant.now().plusSeconds(3600)
        );

        SourceSnapshot saved = transactionPort.executeInTransaction(() -> {
            SourceSnapshot persisted = sourceRepository.save(snapshot);
            eventPublisherPort.publishSourceReady(persisted);
            return persisted;
        });

        SourceSnapshot loaded = sourceRepository.findByDeploymentId(deploymentId).orElseThrow();
        assertEquals(SourceStatus.READY, loaded.getStatus());
        assertEquals(StorageType.S3, loaded.getStorageType());
        assertEquals(1, loaded.getSteps().size());
        assertEquals(FetchStepName.GIT_CLONE, loaded.getSteps().get(0).getStepName());

        var pendingOutbox = outboxRepository.findTop50ByStatusOrderByCreatedAtAsc(OutboxStatus.PENDING);
        assertTrue(pendingOutbox.stream().anyMatch(e -> e.getAggregateId().equals(deploymentId)));

        SourceWebhookDelivery delivery = new SourceWebhookDelivery(
                UUID.randomUUID(),
                repo.getId(),
                "delivery-" + UUID.randomUUID(),
                SourceProvider.GITHUB,
                "push",
                "main",
                "abcdef123456",
                true,
                WebhookProcessingStatus.PROCESSED,
                saved.getId(),
                "{}",
                null,
                Instant.now()
        );
        SourceWebhookDelivery savedDelivery = webhookDeliveryRepository.save(delivery);
        assertTrue(webhookDeliveryRepository.findByDeliveryId(savedDelivery.getDeliveryId()).isPresent());
    }
}
