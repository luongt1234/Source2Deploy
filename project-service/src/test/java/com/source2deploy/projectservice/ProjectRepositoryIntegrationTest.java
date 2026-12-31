package com.source2deploy.projectservice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.common.security.PrincipalResolver;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.projectservice.application.service.ProjectRepositoryCatalog;
import com.source2deploy.projectservice.infrastructure.messaging.outbox.ProjectOutboxRelay;
import com.source2deploy.security.GatewayHop;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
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
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "project.outbox.relay-enabled=false"
})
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
    @Autowired JdbcTemplate db;
    @Autowired ProjectRepositoryCatalog catalog;
    @Autowired ProjectOutboxRelay outboxRelay;
    @MockBean KafkaTemplate<String, Object> kafka;

    @Test
    void bootstrapsPrimaryRepoAndDefaultGrantManagesPolyrepoAndRelaysOutboxWithMonotonicRevisions() throws Exception {
        var createResp = mvc.perform(post("/api/v1/projects")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, "owner-1")
                        .contentType("application/json")
                        .content("""
                                {
                                  "name": "Polyrepo Suite",
                                  "description": "Multi-repo commerce suite",
                                  "repositoryUrl": "https://github.com/example/api.git",
                                  "defaultBranch": "main",
                                  "primarySourceKey": "api"
                                }
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.data.ownerSubject").value("owner-1"))
                .andExpect(jsonPath("$.data.description").value("Multi-repo commerce suite"))
                .andReturn().getResponse().getContentAsString();
        UUID projectId = UUID.fromString(json.readTree(createResp).at("/data/id").asText());

        // Primary repo "api" and owner's default "dev" grant are bootstrapped automatically
        assertTrue(catalog.hasAccessToAll(projectId, "dev", "owner-1", List.of("api")));

        // Register second repository "worker"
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
        // Idempotent duplicate grant must not bump revision or emit another outbox event
        int outboxBeforeDup = countOutbox(projectId, "ProjectGrantChangedEvent");
        mvc.perform(post("/api/v1/projects/" + projectId + "/repositories/worker/grants")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, "owner-1")
                        .contentType("application/json")
                        .content("""
                                {"environment":"prod","principal":"alice"}
                                """))
                .andExpect(status().isCreated());
        assertEquals(outboxBeforeDup, countOutbox(projectId, "ProjectGrantChangedEvent"));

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

        // Revoke alice's grant on worker -> revision 2 (REVOKED), then re-grant -> revision 3 (GRANTED)
        mvc.perform(delete("/api/v1/projects/" + projectId + "/repositories/worker/grants")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, "owner-1")
                        .param("environment", "prod")
                        .param("principal", "alice"))
                .andExpect(status().isNoContent());

        assertFalse(catalog.hasAccessToAll(projectId, "prod", "alice", List.of("api", "worker")));
        assertTrue(catalog.hasAccessToAll(projectId, "prod", "alice", List.of("api")));

        mvc.perform(post("/api/v1/projects/" + projectId + "/repositories/worker/grants")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, "owner-1")
                        .contentType("application/json")
                        .content("""
                                {"environment":"prod","principal":"alice"}
                                """))
                .andExpect(status().isCreated());

        List<Long> aliceWorkerRevisions = db.queryForList("""
                SELECT (payload::jsonb -> 'payload' ->> 'revision')::bigint
                FROM project_outbox_events
                WHERE aggregate_id = ? AND event_type = 'ProjectGrantChangedEvent'
                  AND payload::jsonb -> 'payload' ->> 'sourceKey' = 'worker'
                  AND payload::jsonb -> 'payload' ->> 'principal' = 'alice'
                ORDER BY created_at ASC, (payload::jsonb -> 'payload' ->> 'revision')::bigint ASC
                """, Long.class, projectId);
        assertEquals(List.of(1L, 2L, 3L), aliceWorkerRevisions);

        // Verify relay failure backoff, then successful publish
        reset(kafka);
        when(kafka.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("broker down")));
        assertEquals(0, outboxRelay.relayBatch());
        Integer failedAttempts = db.queryForObject(
                "SELECT max(attempts) FROM project_outbox_events WHERE aggregate_id = ? AND status = 'PENDING'",
                Integer.class, projectId);
        assertNotNull(failedAttempts);
        assertTrue(failedAttempts >= 1);

        // Reset next_attempt_at so relay retries immediately when broker recovers
        db.update("UPDATE project_outbox_events SET next_attempt_at = now() - interval '1 second' WHERE aggregate_id = ?", projectId);
        reset(kafka);
        when(kafka.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.completedFuture(null));
        int published = outboxRelay.relayBatch();
        assertTrue(published >= 5);
        Integer remainingPending = db.queryForObject(
                "SELECT count(*) FROM project_outbox_events WHERE aggregate_id = ? AND status = 'PENDING'",
                Integer.class, projectId);
        assertEquals(0, remainingPending);
        Integer wrongTopic = db.queryForObject(
                "SELECT count(*) FROM project_outbox_events WHERE aggregate_id = ? AND topic <> ?",
                Integer.class, projectId, KafkaTopics.PROJECT_EVENTS);
        assertEquals(0, wrongTopic);
    }

    @Test
    void enforcesOwnershipMemberReadAdminAccessAndPerOwnerCaseInsensitiveNameConflictWithI18n() throws Exception {
        String ownerA = "owner-a-" + UUID.randomUUID();
        String ownerB = "owner-b-" + UUID.randomUUID();
        String memberC = "member-c-" + UUID.randomUUID();
        String adminUser = "admin-" + UUID.randomUUID();

        // Owner A creates "Orders"
        UUID projectA = createProject(ownerA, "Orders", "https://github.com/example/orders-a.git");

        // Owner B can create a project with the exact same name "Orders"
        UUID projectB = createProject(ownerB, "Orders", "https://github.com/example/orders-b.git");
        assertNotEquals(projectA, projectB);

        // Owner A cannot create "orders" (case-insensitive duplicate) -> 409 localized in vi & en
        mvc.perform(post("/api/v1/projects")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, ownerA)
                        .header("Accept-Language", "vi")
                        .contentType("application/json")
                        .content("""
                                {"name":"orders","repositoryUrl":"https://github.com/example/orders-dup.git"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PROJECT_NAME_CONFLICT"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("đã tồn tại")));

        mvc.perform(post("/api/v1/projects")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, ownerA)
                        .header("Accept-Language", "en")
                        .contentType("application/json")
                        .content("""
                                {"name":"ORDERS","repositoryUrl":"https://github.com/example/orders-dup2.git"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PROJECT_NAME_CONFLICT"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("already exists")));

        // Owner B only sees their own project in GET /api/v1/projects
        mvc.perform(get("/api/v1/projects")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, ownerB))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(projectB.toString()));

        // Owner B is forbidden from reading or modifying Owner A's project, repos or grants
        mvc.perform(get("/api/v1/projects/" + projectA)
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, ownerB))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/projects/" + projectA)
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, ownerB)
                        .contentType("application/json")
                        .content("""
                                {"name":"Hijacked"}
                                """))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/projects/" + projectA + "/archive")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, ownerB))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/projects/" + projectA + "/repositories/primary/grants")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, ownerB)
                        .contentType("application/json")
                        .content("""
                                {"environment":"prod","principal":"owner-b"}
                                """))
                .andExpect(status().isForbidden());

        // Owner A grants memberC access on primary repo -> memberC can list & view, but cannot mutate or manage grants
        mvc.perform(post("/api/v1/projects/" + projectA + "/repositories/primary/grants")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, ownerA)
                        .contentType("application/json")
                        .content("""
                                {"environment":"dev","principal":"%s"}
                                """.formatted(memberC)))
                .andExpect(status().isCreated());

        mvc.perform(get("/api/v1/projects")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, memberC))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(projectA.toString()));

        mvc.perform(get("/api/v1/projects/" + projectA + "/repositories")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, memberC))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1));

        mvc.perform(get("/api/v1/projects/" + projectA + "/repositories/primary/grants")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, memberC))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/projects/" + projectA)
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, memberC)
                        .contentType("application/json")
                        .content("""
                                {"description":"member edit"}
                                """))
                .andExpect(status().isForbidden());

        // ADMIN can view across owners and update any project
        mvc.perform(get("/api/v1/projects")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, adminUser)
                        .header(PrincipalResolver.ROLES_HEADER, "ADMIN")
                        .param("keyword", "Orders"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(org.hamcrest.Matchers.greaterThanOrEqualTo(2)));

        mvc.perform(patch("/api/v1/projects/" + projectA)
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, adminUser)
                        .header(PrincipalResolver.ROLES_HEADER, "ADMIN")
                        .contentType("application/json")
                        .content("""
                                {"description":"Admin updated"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.description").value("Admin updated"));
    }

    @Test
    void supportsPaginationUpdateSecondaryRepoDeletionPrimaryProtectionAndArchiveRevocation() throws Exception {
        String owner = "owner-life-" + UUID.randomUUID();
        UUID p1 = createProject(owner, "Alpha Billing", "https://github.com/example/alpha-billing.git");
        UUID p2 = createProject(owner, "Beta Search", "https://github.com/example/beta-search.git");
        UUID p3 = createProject(owner, "Gamma Billing", "https://github.com/example/gamma-billing.git");

        // Pagination & keyword filter
        mvc.perform(get("/api/v1/projects")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner)
                        .param("page", "0")
                        .param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.totalElements").value(3))
                .andExpect(jsonPath("$.data.totalPages").value(2))
                .andExpect(jsonPath("$.data.hasNext").value(true));

        mvc.perform(get("/api/v1/projects")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner)
                        .param("keyword", "billing"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2));

        // Update project p1 details & sync primary repo defaultBranch
        mvc.perform(patch("/api/v1/projects/" + p1)
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner)
                        .contentType("application/json")
                        .content("""
                                {"name":"Alpha Billing v2","description":"Updated","defaultBranch":"release"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("Alpha Billing v2"))
                .andExpect(jsonPath("$.data.defaultBranch").value("release"));

        String syncedBranch = db.queryForObject(
                "SELECT default_branch FROM project_repositories WHERE project_id = ? AND source_key = 'primary'",
                String.class, p1);
        assertEquals("release", syncedBranch);

        // Renaming p1 to p2's name conflicts -> 409
        mvc.perform(patch("/api/v1/projects/" + p1)
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner)
                        .contentType("application/json")
                        .content("""
                                {"name":"beta search"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PROJECT_NAME_CONFLICT"));

        // Primary repo cannot be deleted -> 409 PRIMARY_REPOSITORY_PROTECTED
        mvc.perform(delete("/api/v1/projects/" + p1 + "/repositories/primary")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PRIMARY_REPOSITORY_PROTECTED"));

        // Secondary repo can be deleted and revokes its grants via outbox
        mvc.perform(post("/api/v1/projects/" + p1 + "/repositories")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner)
                        .contentType("application/json")
                        .content("""
                                {"sourceKey":"worker","repositoryUrl":"https://github.com/example/alpha-worker.git"}
                                """))
                .andExpect(status().isCreated());
        mvc.perform(post("/api/v1/projects/" + p1 + "/repositories/worker/grants")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner)
                        .contentType("application/json")
                        .content("""
                                {"environment":"staging","principal":"dev-1"}
                                """))
                .andExpect(status().isCreated());

        mvc.perform(delete("/api/v1/projects/" + p1 + "/repositories/worker")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner))
                .andExpect(status().isNoContent());

        Integer workerRevokedEvents = db.queryForObject("""
                SELECT count(*) FROM project_outbox_events
                WHERE aggregate_id = ? AND event_type = 'ProjectGrantChangedEvent'
                  AND payload::jsonb -> 'payload' ->> 'sourceKey' = 'worker'
                  AND payload::jsonb -> 'payload' ->> 'action' = 'REVOKED'
                """, Integer.class, p1);
        assertEquals(1, workerRevokedEvents);

        // Archive p1 -> revokes all remaining grants (including owner's default dev grant) & blocks future writes
        mvc.perform(post("/api/v1/projects/" + p1 + "/archive")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ARCHIVED"));

        assertFalse(catalog.hasAccessToAll(p1, "dev", owner, List.of("primary")));
        Integer remainingGrants = db.queryForObject(
                "SELECT count(*) FROM project_repository_grants WHERE project_id = ?", Integer.class, p1);
        assertEquals(0, remainingGrants);

        // Idempotent second archive succeeds
        mvc.perform(post("/api/v1/projects/" + p1 + "/archive")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("ARCHIVED"));

        // Archived project rejects PATCH, register repo and grant with 409 PROJECT_ARCHIVED
        mvc.perform(patch("/api/v1/projects/" + p1)
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner)
                        .contentType("application/json")
                        .content("""
                                {"description":"Should fail"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PROJECT_ARCHIVED"));

        mvc.perform(post("/api/v1/projects/" + p1 + "/repositories")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner)
                        .contentType("application/json")
                        .content("""
                                {"sourceKey":"extra","repositoryUrl":"https://github.com/example/extra.git"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PROJECT_ARCHIVED"));

        // Status filter separates ARCHIVED vs ACTIVE
        mvc.perform(get("/api/v1/projects")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner)
                        .param("status", "ARCHIVED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(1))
                .andExpect(jsonPath("$.data.items[0].id").value(p1.toString()));

        mvc.perform(get("/api/v1/projects")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner)
                        .param("status", "ACTIVE"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalElements").value(2));
        assertNotNull(p3);
    }

    @Test
    void handlesUnauthorizedNotFoundValidationAndIdempotentRevokeEdgeCases() throws Exception {
        String owner = "owner-edge-" + UUID.randomUUID();
        UUID missingProject = UUID.randomUUID();

        // Missing X-S2D-User-Subject with valid Gateway key -> 401 Unauthorized
        mvc.perform(get("/api/v1/projects")
                        .header(GatewayHop.KEY_HEADER, KEY))
                .andExpect(status().isUnauthorized());

        // Missing project -> 404 PROJECT_NOT_FOUND
        mvc.perform(get("/api/v1/projects/" + missingProject)
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROJECT_NOT_FOUND"));

        mvc.perform(patch("/api/v1/projects/" + missingProject)
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner)
                        .contentType("application/json")
                        .content("""
                                {"name":"Missing"}
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROJECT_NOT_FOUND"));

        // Invalid request payloads -> 400 Bad Request
        mvc.perform(post("/api/v1/projects")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner)
                        .contentType("application/json")
                        .content("""
                                {"name":"a","repositoryUrl":"http://evil.example.com/repo.git"}
                                """))
                .andExpect(status().isBadRequest());

        UUID projectId = createProject(owner, "Edge Project", "https://github.com/example/edge-app.git");

        // Missing repository -> 404 REPOSITORY_NOT_FOUND
        mvc.perform(delete("/api/v1/projects/" + projectId + "/repositories/nonexistent")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("REPOSITORY_NOT_FOUND"));

        // Invalid sourceKey -> 400 Bad Request
        mvc.perform(post("/api/v1/projects/" + projectId + "/repositories")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner)
                        .contentType("application/json")
                        .content("""
                                {"sourceKey":"../BAD","repositoryUrl":"https://github.com/example/edge2.git"}
                                """))
                .andExpect(status().isBadRequest());

        // Idempotent revoke for non-existent grant returns 204 and emits no outbox event
        int outboxBefore = countOutbox(projectId, "ProjectGrantChangedEvent");
        mvc.perform(delete("/api/v1/projects/" + projectId + "/repositories/primary/grants")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner)
                        .param("environment", "prod")
                        .param("principal", "nobody"))
                .andExpect(status().isNoContent());
        assertEquals(outboxBefore, countOutbox(projectId, "ProjectGrantChangedEvent"));

        // Resync grants endpoint re-enqueues active grants with bumped revisions; non-owner is forbidden (403)
        mvc.perform(post("/api/v1/projects/" + projectId + "/grants/resync")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, "intruder"))
                .andExpect(status().isForbidden());

        mvc.perform(post("/api/v1/projects/" + projectId + "/grants/resync")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, owner))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.code").value("GRANT_RESYNCED"))
                .andExpect(jsonPath("$.data.queuedEvents").value(1));

        // Poison-pill outbox row transitions to DEAD_LETTER once maxAttempts is reached
        UUID poisonId = UUID.randomUUID();
        db.update("""
                INSERT INTO project_outbox_events (id, aggregate_id, topic, partition_key, event_type, payload, status, attempts, next_attempt_at)
                VALUES (?, ?, 'project.events', ?, 'ProjectGrantChangedEvent', '{not-valid-json', 'PENDING', 9, now() - interval '1 second')
                """, poisonId, projectId, projectId.toString());
        outboxRelay.relayBatch();
        String poisonStatus = db.queryForObject(
                "SELECT status FROM project_outbox_events WHERE id = ?", String.class, poisonId);
        assertEquals("DEAD_LETTER", poisonStatus);
    }

    private UUID createProject(String subject, String name, String repoUrl) throws Exception {
        String body = mvc.perform(post("/api/v1/projects")
                        .header(GatewayHop.KEY_HEADER, KEY)
                        .header(GatewayHop.SUBJECT_HEADER, subject)
                        .contentType("application/json")
                        .content("""
                                {"name":"%s","repositoryUrl":"%s","defaultBranch":"main"}
                                """.formatted(name, repoUrl)))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        JsonNode root = json.readTree(body);
        return UUID.fromString(root.at("/data/id").asText());
    }

    private int countOutbox(UUID projectId, String eventType) {
        Integer count = db.queryForObject(
                "SELECT count(*) FROM project_outbox_events WHERE aggregate_id = ? AND event_type = ?",
                Integer.class, projectId, eventType);
        return count != null ? count : 0;
    }
}
