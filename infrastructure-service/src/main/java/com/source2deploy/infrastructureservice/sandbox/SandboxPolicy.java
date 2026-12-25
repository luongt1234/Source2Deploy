package com.source2deploy.infrastructureservice.sandbox;

import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.ServiceDefinition.Visibility;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "release.sandbox.enabled", havingValue = "true")
class SandboxPolicy {
    record Grant(int uid, int memoryMb, int cpuMillis, Map<String, UUID> secrets,
                 String database, long schemaVersion) {
        Grant(int uid, int memoryMb, int cpuMillis, Map<String, UUID> secrets) {
            this(uid, memoryMb, cpuMillis, secrets, null, 0);
        }
    }

    static class Denied extends RuntimeException {
        Denied(String code) { super(code); }
    }

    private final JdbcTemplate db;
    private final String registry;

    SandboxPolicy(JdbcTemplate db, @Value("${release.sandbox.registry:localhost:5000/source2deploy}") String registry) {
        this.db = db;
        this.registry = registry;
    }

    Map<String, Grant> authorize(GroupInfrastructureRequestedEvent request) {
        if (request.workloads().isEmpty()) throw new Denied("MISSING_WORKLOADS");
        if (request.workloads().size() > 20) throw new Denied("QUOTA_EXCEEDED");
        var grants = new TreeMap<String, Grant>();
        var project = request.projectId();
        var env = request.environment();
        request.workloads().forEach((key, spec) -> {
            var check = spec.readiness();
            if (key.length() > 63 || !key.matches("[a-z0-9]+(-[a-z0-9]+)*") || key.equals("localhost") || key.equals("ingress-proxy") || key.startsWith("s2d-db-")
                    || check != null && (!check.path().matches("/[a-zA-Z0-9/._-]{0,255}") || check.timeoutSeconds() > 300))
                throw new Denied("INVALID_WORKLOAD");
            var image = request.images().get(key);
            if (!image.startsWith(registry + "/" + project + "/" + key + "@"))
                throw new Denied("REGISTRY_DENIED");
            var grant = db.query("""
                    select * from sandbox_services where project_id=? and environment=? and service_key=? for share
                    """, rs -> {
                if (!rs.next() || rs.getInt("port") != spec.port()
                        || spec.visibility() == Visibility.PUBLIC && !rs.getBoolean("allow_public"))
                    throw new Denied("SERVICE_DENIED");
                if (!rs.getBoolean("registry_read")) throw new Denied("REGISTRY_DENIED");
                if (rs.getString("database_name") != null) {
                    require("MIGRATION_BLOCKED", """
                            select 1 from sandbox_migrations where project_id=? and environment=? and service_key=?
                              and database_name=? and schema_version=? and approved_by is not null
                              and backwards_compatible and status in ('APPLIED','PENDING') for share
                            """, project, env, key, rs.getString("database_name"), rs.getLong("schema_version"));
                }
                return new Grant(rs.getInt("uid"), rs.getInt("memory_mb"), rs.getInt("cpu_millis"), new TreeMap<>(),
                        rs.getString("database_name"), rs.getLong("schema_version"));
            }, project, env, key);
            // Existing operator reviews can still veto a release. Only SandboxImages can authorize a digest.
            if (!db.queryForList("""
                    select 1 from sandbox_image_reviews where project_id=? and environment=? and service_key=?
                      and image_ref=? and not (scan_passed and sbom_verified and provenance_verified and signature_verified
                      and retain_until > now() + interval '7 days') for share
                    """, Integer.class, project, env, key, image).isEmpty()) throw new Denied("IMAGE_REJECTED");
            spec.configRefs().forEach((name, ref) -> {
                var version = UUID.fromString(ref.substring("s2d-secret://".length(), ref.lastIndexOf('/')));
                require("SECRET_DENIED", """
                        select 1 from sandbox_secret_versions where project_id=? and environment=? and service_key=?
                          and var_key=? and version_id=? and enabled for share
                        """, project, env, key, name, version);
                grant.secrets().put(name, version);
            });
            grants.put(key, grant);
        });
        if (grants.values().stream().mapToInt(Grant::memoryMb).sum() > 8192
                || grants.values().stream().mapToInt(Grant::cpuMillis).sum() > 8000)
            throw new Denied("QUOTA_EXCEEDED");
        return grants;
    }

    private void require(String code, String query, Object... args) {
        if (db.queryForList(query, Integer.class, args).isEmpty()) throw new Denied(code);
    }
}
