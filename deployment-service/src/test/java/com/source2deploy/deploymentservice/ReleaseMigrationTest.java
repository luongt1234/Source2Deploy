package com.source2deploy.deploymentservice;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.DriverManager;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class ReleaseMigrationTest {
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Test
    void upgradeFromV5PreservesExistingDeployments() throws Exception {
        var config = Flyway.configure().dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        config.target("5").load().migrate();
        try (var connection = DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("""
                    insert into deployments(id,project_id,repository_url,branch,status)
                    values(gen_random_uuid(),gen_random_uuid(),'test','main','COMPLETED')
                    """);
            config.target("latest").load().migrate();
            try (var result = statement.executeQuery("""
                    select status,release_group_id,service_key,manifest_version from deployments
                    """)) {
                assertTrue(result.next());
                assertEquals("COMPLETED", result.getString(1));
                for (int i = 2; i <= 4; i++) assertNull(result.getObject(i));
            }
        }
    }
}
