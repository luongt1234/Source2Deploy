package com.source2deploy.projectservice;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.projectservice.application.service.ProjectRepositoryCatalog;
import com.source2deploy.security.GatewayHop;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Files;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {"spring.kafka.listener.auto-startup=false"})
@AutoConfigureMockMvc
class ProjectRepositoryIntegrationTest {
    private static final String KEY = "a".repeat(64);

    @Container
    static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void config(DynamicPropertyRegistry registry) throws Exception {
        var keyFile = Files.createTempFile("project-test-", ".key");
        Files.writeString(keyFile, KEY);
        keyFile.toFile().deleteOnExit();
        registry.add("spring.datasource.url", pg::getJdbcUrl);
        registry.add("spring.datasource.username", pg::getUsername);
        registry.add("spring.datasource.password", pg::getPassword);
        registry.add("security.gateway.key-file", keyFile::toString);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired ProjectRepositoryCatalog catalog;
    @MockBean KafkaTemplate<String, Object> kafka;

    @Test
    void managesMultipleRepositoriesAndPerRepositoryGrants() throws Exception {
        var createResp = mvc.perform(post("/api/v1/projects")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, "owner-1")
                        .contentType("application/json")
                        .content("""
                                {"name":"Polyrepo Suite","repositoryUrl":"https://github.com/example/api.git","defaultBranch":"main"}
                                """))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID projectId = UUID.fromString(json.readTree(createResp).at("/data/id").asText());

        mvc.perform(post("/api/v1/projects/" + projectId + "/repositories")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, "owner-1")
                        .contentType("application/json")
                        .content("""
                                {"sourceKey":"api","repositoryUrl":"https://github.com/example/api.git","defaultBranch":"main"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.sourceKey").value("api"));

        mvc.perform(post("/api/v1/projects/" + projectId + "/repositories")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, "owner-1")
                        .contentType("application/json")
                        .content("""
                                {"sourceKey":"worker","repositoryUrl":"https://github.com/example/worker.git","defaultBranch":"develop"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.sourceKey").value("worker"));

        // Duplicate sourceKey or URL rejected with 409
        mvc.perform(post("/api/v1/projects/" + projectId + "/repositories")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, "owner-1")
                        .contentType("application/json")
                        .content("""
                                {"sourceKey":"api","repositoryUrl":"https://github.com/example/other.git","defaultBranch":"main"}
                                """))
                .andExpect(status().isConflict());

        mvc.perform(get("/api/v1/projects/" + projectId + "/repositories")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, "owner-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(2));

        // Grant alice access to both api & worker, bob only to api
        for (String repo : List.of("api", "worker")) {
            mvc.perform(post("/api/v1/projects/" + projectId + "/repositories/" + repo + "/grants")
                            .header(GatewayHop.KEY_HEADER, KEY)
                            .header(GatewayHop.SUBJECT_HEADER, "owner-1")
                            .contentType("application/json")
                            .content("""
                                    {"environment":"prod","principal":"alice"}
                                    """))
                    .andExpect(status().isCreated());
        }
        mvc.perform(post("/api/v1/projects/" + projectId + "/repositories/api/grants")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, "owner-1")
                        .contentType("application/json")
                        .content("""
                                {"environment":"prod","principal":"bob"}
                                """))
                .andExpect(status().isCreated());

        assertTrue(catalog.hasAccessToAll(projectId, "prod", "alice", List.of("api", "worker")));
        assertFalse(catalog.hasAccessToAll(projectId, "prod", "bob", List.of("api", "worker")));
        assertTrue(catalog.hasAccessToAll(projectId, "prod", "bob", List.of("api")));

        // Revoking alice's grant on worker removes combined access
        mvc.perform(delete("/api/v1/projects/" + projectId + "/repositories/worker/grants")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, "owner-1")
                        .param("environment", "prod")
                        .param("principal", "alice"))
                .andExpect(status().isNoContent());

        assertFalse(catalog.hasAccessToAll(projectId, "prod", "alice", List.of("api", "worker")));
        assertTrue(catalog.hasAccessToAll(projectId, "prod", "alice", List.of("api")));
    }
}
