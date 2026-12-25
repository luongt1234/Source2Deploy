package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Compile additive changes only. No SQL fragments, defaults, constraints or expressions from a manifest. */
record SandboxChangePlan(long version, String digest, boolean applied, boolean writable, List<Operation> statements) {
    record Operation(String sql, Map<String, String> columns) {}

    private static final Set<String> TYPES = Set.of("BIGINT", "INTEGER", "TEXT", "BOOLEAN", "UUID", "TIMESTAMPTZ", "JSONB");

    static List<Operation> compile(ObjectMapper json, String plan) {
        if (plan == null || plan.length() > 65536) throw blocked();
        JsonNode changes;
        try {
            changes = json.readTree(plan);
        } catch (JsonProcessingException malformed) {
            throw blocked();
        }
        if (!changes.isArray() || changes.isEmpty() || changes.size() > 64) throw blocked();
        var statements = new ArrayList<Operation>();
        for (var change : changes) {
            String name = change.path("table").asText("");
            var table = identifier(name);
            var expected = new HashMap<String, String>();
            var columns = change.path("columns");
            if (change.size() != 3 || !columns.isObject() || columns.isEmpty() || columns.size() > 64) throw blocked();
            var definitions = new ArrayList<String>();
            columns.fields().forEachRemaining(entry -> {
                String type = entry.getValue().asText();
                if (!TYPES.contains(type) || entry.getKey().equals("id")) throw blocked();
                expected.put(name + "." + entry.getKey(), type.equals("TIMESTAMPTZ") ? "TIMESTAMP WITH TIME ZONE" : type);
                definitions.add(identifier(entry.getKey()) + " " + type);
            });
            String sql = switch (change.path("op").asText()) {
                case "CREATE_TABLE" -> {
                    expected.put(name + ".id", "BIGINT");
                    yield "create table s2d_app." + table
                            + " (id bigint generated always as identity primary key, " + String.join(", ", definitions) + ")";
                }
                case "ADD_COLUMN" -> "alter table s2d_app." + table
                        + " add column " + String.join(", add column ", definitions);
                default -> throw blocked();
            };
            statements.add(new Operation(sql, Map.copyOf(expected)));
        }
        return List.copyOf(statements);
    }

    private static String identifier(String value) {
        if (!value.matches("[a-z][a-z0-9_]{0,62}") || value.startsWith("pg_")) throw blocked();
        return "\"" + value + "\"";
    }

    static SandboxPolicy.Denied blocked() {
        return new SandboxPolicy.Denied("MIGRATION_BLOCKED");
    }
}
