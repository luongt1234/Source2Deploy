package com.source2deploy.projectservice;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.DriverManager;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class ProjectMigrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void upgradeFromV1BackfillsOwnerSubjectAndPrimaryRepository() throws Exception {
        var config = Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        config.target("1").load().migrate();

        UUID legacyId = UUID.randomUUID();
        UUID v2ProjectId = UUID.randomUUID();
        try (var conn = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             var stmt = conn.createStatement()) {
            stmt.execute("""
                    INSERT INTO projects (id, name, repository_url, default_branch, status)
                    VALUES ('%s', 'Legacy App', 'https://github.com/example/legacy.git', 'main', 'ACTIVE')
                    """.formatted(legacyId));

            // Upgrade to V2, seed a V2 project with an explicit repository and grant, then upgrade to latest (V3)
            config.target("2").load().migrate();
            stmt.execute("""
                    INSERT INTO projects (id, name, repository_url, default_branch, status)
                    VALUES ('%s', 'V2 Polyrepo', 'https://github.com/example/v2-api.git', 'main', 'ACTIVE')
                    """.formatted(v2ProjectId));
            stmt.execute("""
                    INSERT INTO project_repositories (id, project_id, source_key, repository_url, default_branch)
                    VALUES (gen_random_uuid(), '%s', 'api', 'https://github.com/example/v2-api.git', 'main')
                    """.formatted(v2ProjectId));
            stmt.execute("""
                    INSERT INTO project_repository_grants (project_id, source_key, environment, principal)
                    VALUES ('%s', 'api', 'prod', 'v2-user')
                    """.formatted(v2ProjectId));

            config.target("latest").load().migrate();

            try (var rs = stmt.executeQuery("SELECT owner_subject, status FROM projects WHERE id = '" + legacyId + "'")) {
                assertTrue(rs.next());
                assertEquals("legacy-system", rs.getString(1));
                assertEquals("ACTIVE", rs.getString(2));
            }

            try (var rs = stmt.executeQuery(
                    "SELECT source_key, repository_url, default_branch FROM project_repositories WHERE project_id = '" + legacyId + "'")) {
                assertTrue(rs.next());
                assertEquals("primary", rs.getString(1));
                assertEquals("https://github.com/example/legacy.git", rs.getString(2));
                assertEquals("main", rs.getString(3));
            }

            try (var rs = stmt.executeQuery(
                    "SELECT revision, active FROM project_grant_ledger WHERE project_id = '" + v2ProjectId + "' AND principal = 'v2-user'")) {
                assertTrue(rs.next());
                assertEquals(1L, rs.getLong(1));
                assertTrue(rs.getBoolean(2));
            }
        }
    }
}
