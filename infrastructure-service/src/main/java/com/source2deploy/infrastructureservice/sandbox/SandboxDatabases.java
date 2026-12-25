package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static com.source2deploy.infrastructureservice.sandbox.SandboxChangePlan.blocked;

@Component
@ConditionalOnProperty(name = "release.sandbox.enabled", havingValue = "true")
@EnableConfigurationProperties(SandboxDatabaseTargets.class)
class SandboxDatabases {
    private record Batch(SandboxDatabaseTargets.Target target, List<SandboxChangePlan> revisions) {}

    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final SandboxDatabaseTargets targets;

    SandboxDatabases(JdbcTemplate db, ObjectMapper json, SandboxDatabaseTargets targets) {
        this.db = db;
        this.json = json;
        this.targets = targets;
    }

    void prepare(GroupInfrastructureRequestedEvent cmd, Map<String, SandboxPolicy.Grant> grants) {
        var batches = new ArrayList<Batch>();
        var fingerprint = new TreeMap<String, List<String>>();
        // Validate every service before opening a target connection. Always lock in service order.
        new TreeMap<>(grants).forEach((service, grant) -> {
            if (grant.database() == null) return;
            var target = targets.resolve(cmd.projectId(), cmd.environment(), service, grant.database());
            var plans = db.query("""
                    select schema_version, status, plan::text, access_mode, approved_digest,
                           approved_digest = sandbox_migration_digest(m) as verified
                    from sandbox_migrations m
                    where project_id=? and environment=? and service_key=? and database_name=? and schema_version<=?
                      and approved_by is not null and backwards_compatible and status in ('APPLIED','PENDING')
                      and runtime_role=? and access_mode is not null
                    order by schema_version for update
                    """, (rs, row) -> {
                long version = rs.getLong("schema_version");
                if (version != row + 1L || !rs.getBoolean("verified")) throw blocked();
                return new SandboxChangePlan(version, rs.getString("approved_digest"),
                        "APPLIED".equals(rs.getString("status")), "READ_WRITE".equals(rs.getString("access_mode")),
                        SandboxChangePlan.compile(json, rs.getString("plan")));
            }, cmd.projectId(), cmd.environment(), service, grant.database(), grant.schemaVersion(), target.runtimeRole());
            if (plans.size() != grant.schemaVersion()) throw blocked();
            batches.add(new Batch(target, plans));
            fingerprint.put(service, plans.stream().map(SandboxChangePlan::digest).toList());
        });

        // A replay cannot pick up another schema version or newly added database.
        var snapshot = json.valueToTree(fingerprint).toString();
        if (db.update("""
                update sandbox_commands set database_plans=?::jsonb where command_id=?
                  and (database_plans=?::jsonb or (database_plans is null and (status='PENDING' or ?)))
                """, snapshot, cmd.commandId(), snapshot, batches.isEmpty()) != 1)
            throw blocked();

        for (var batch : batches) {
            var target = batch.target();
            try {
                PostgresSandboxMigration.apply(target, batch.revisions());
            } catch (PostgresSandboxMigration.Failed failed) {
                db.update("""
                        update sandbox_migrations set status='FAILED', failed_at=now()
                        where project_id=? and environment=? and database_name=? and schema_version=? and status='PENDING'
                        """, cmd.projectId(), cmd.environment(), target.databaseName(), failed.version);
                throw new SandboxPolicy.Denied("MIGRATION_FAILED");
            }
            db.update("""
                    update sandbox_migrations set status='APPLIED', applied_at=now()
                    where project_id=? and environment=? and service_key=? and database_name=?
                      and schema_version<=? and status='PENDING'
                    """, cmd.projectId(), cmd.environment(), target.serviceKey(), target.databaseName(), batch.revisions().size());
        }
    }
}
