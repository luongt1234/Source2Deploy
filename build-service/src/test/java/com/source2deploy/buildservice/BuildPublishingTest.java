package com.source2deploy.buildservice;

import com.source2deploy.buildservice.application.port.output.BuildEventPublisherPort;
import com.source2deploy.buildservice.application.port.output.RegistryEventPublisherPort;
import com.source2deploy.buildservice.application.service.BuildApplicationService;
import com.source2deploy.buildservice.domain.model.BuildJob;
import com.source2deploy.buildservice.infrastructure.configuration.BuildBeanConfig;
import com.source2deploy.buildservice.infrastructure.configuration.RegistryBeanConfig;
import com.source2deploy.buildservice.infrastructure.persistence.BuildJobPersistenceAdapter;
import com.source2deploy.buildservice.infrastructure.persistence.ContainerImagePersistenceAdapter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@DataJpaTest(properties = "spring.jpa.hibernate.ddl-auto=validate")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({BuildBeanConfig.class, RegistryBeanConfig.class, BuildJobPersistenceAdapter.class,
        ContainerImagePersistenceAdapter.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Testcontainers
class BuildPublishingTest {
    @Container
    static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", postgres::getJdbcUrl);
        properties.add("spring.datasource.username", postgres::getUsername);
        properties.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired BuildApplicationService builds;
    @Autowired JdbcTemplate db;
    @MockBean RegistryEventPublisherPort imageEvents;
    @MockBean BuildEventPublisherPort buildEvents;

    @Test
    void retriesAfterPublicationFailureReuseTheCommittedBuildAndImage() {
        UUID buildId = UUID.randomUUID();
        UUID deployment = UUID.randomUUID();
        UUID project = UUID.randomUUID();
        doThrow(new IllegalStateException("broker unavailable")).doNothing()
                .when(imageEvents).publishImagePushed(any());

        assertThrows(IllegalStateException.class, () -> builds.triggerBuild(buildId, deployment, project, "1234567"));
        verifyNoInteractions(buildEvents);
        BuildJob job = builds.triggerBuild(buildId, deployment, project, "1234567");

        assertNotNull(job.getImageDigest());
        assertEquals(job.getImageDigest(), db.queryForObject(
                "select image_digest from container_images where deployment_id = ?", String.class, deployment));
        assertEquals(job.getImageDigest(), builds.getJobById(buildId).getImageDigest());
        verify(buildEvents).publishBuildCompleted(job);
    }
}
