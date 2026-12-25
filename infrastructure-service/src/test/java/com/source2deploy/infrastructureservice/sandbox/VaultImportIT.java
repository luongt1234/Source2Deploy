package com.source2deploy.infrastructureservice.sandbox;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class VaultImportIT {
    @Test
    void importsOnceChecksScopeAndNeverOverwritesOrDeletesSource(@TempDir Path dir) throws Exception {
        try (var vault = new VaultFixture(); var pg = new PostgreSQLContainer<>("postgres:16-alpine")) {
            vault.start();
            pg.start();
            var project = UUID.randomUUID();
            var store = vault.setup(dir,project);
            var ds = new DriverManagerDataSource(pg.getJdbcUrl(),pg.getUsername(),pg.getPassword());
            var db = new JdbcTemplate(ds);
            db.execute("create table deployments(id uuid,project_id uuid,environment text,service_key text,release_group_id uuid)");
            db.execute("create table deployment_env_vars(id uuid,deployment_id uuid,var_key text,var_value text)");
            var row = UUID.randomUUID();
            var deployment = UUID.randomUUID();
            db.update("insert into deployments values (?,?,'test','api',?)",deployment,project,UUID.randomUUID());
            db.update("insert into deployment_env_vars values (?,?,'TOKEN',?)",row,deployment,"fake\nvalue");
            var ref = new VaultSecrets.Ref(project,"test","api","TOKEN",UUID.randomUUID());
            var writer = dir.resolve("writer.token");
            try (var connection = ds.getConnection()) {
                VaultImport.copy(connection,row,ref,store,writer);
                VaultImport.copy(connection,row,ref,store,writer);
                assertEquals("fake\nvalue",db.queryForObject("select var_value from deployment_env_vars",String.class));
                var other = new VaultSecrets.Ref(project,"test","worker","TOKEN",ref.version());
                assertThrows(SandboxPolicy.Denied.class,()->VaultImport.copy(connection,row,other,store,writer));
                assertThrows(SandboxPolicy.Denied.class,()->store.copyAndVerify(other,new byte[]{1},writer));
                db.update("update deployment_env_vars set var_value='changed'");
                assertThrows(SandboxPolicy.Denied.class,()->VaultImport.copy(connection,row,ref,store,writer));
                assertEquals("fake\nvalue",new String(store.read(ref),java.nio.charset.StandardCharsets.UTF_8));
            }
        }
    }
}
