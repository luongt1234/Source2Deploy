package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SandboxChangePlanTest {
    private final ObjectMapper json = new ObjectMapper();

    @ParameterizedTest
    @ValueSource(strings = {
            "[]", "null", "{}", "create table untrusted(id int)",
            """
            [{"op":"ADD_COLUMN","table":"public.orders","columns":{"note":"TEXT"}}]
            """,
            """
            [{"op":"CREATE_TABLE","table":"orders","columns":{"id":"INTEGER"}}]
            """,
            """
            [{"op":"ADD_COLUMN","table":"orders","columns":{"note":"TEXT NOT NULL"}}]
            """,
            """
            [{"op":"ADD_COLUMN","table":"orders","columns":{"note":"TEXT"},"default":"unknown"}]
            """,
            """
            [{"op":"DROP_COLUMN","table":"orders","columns":{"note":"TEXT"}}]
            """,
            """
            [{"op":"CREATE_TABLE","table":"orders","columns":{"bad name":"TEXT"}}]
            """
    })
    void rejectsNonAdditiveChangesAndSqlFragments(String plan) {
        assertEquals("MIGRATION_BLOCKED", assertThrows(SandboxPolicy.Denied.class,
                () -> SandboxChangePlan.compile(json, plan)).getMessage());
    }

    @Test
    void targetCredentialsCannotBeSharedAcrossEnvironments() {
        var project = UUID.randomUUID();
        var first = new SandboxDatabaseTargets.Target(project,"test","api","orders","localhost",5432,
                "owner_a", Path.of("fixture"), "api_app",null);
        var second = new SandboxDatabaseTargets.Target(project,"dev","api","other","localhost",5432,
                "owner_b", Path.of("fixture"), "api_app",null);
        var targets = new SandboxDatabaseTargets(List.of(first, second));
        assertThrows(SandboxPolicy.Denied.class, () -> targets.resolve(project,"test","api","orders"));
        assertThrows(SandboxPolicy.Denied.class, () -> targets.resolve(project,"dev","api","orders"));
        assertThrows(SandboxPolicy.Denied.class, () -> targets.resolve(UUID.randomUUID(),"test","api","orders"));
    }
}
