package com.source2deploy.infrastructureservice.sandbox;

import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.ServiceDefinition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
@ConditionalOnProperty(name = "release.sandbox.enabled", havingValue = "true")
class SandboxCluster {
    private final JdbcTemplate db;
    private final DockerCli docker;

    SandboxCluster(JdbcTemplate db, DockerCli docker) {
        this.db = db;
        this.docker = docker;
    }

    record Claim(String engine, String payload, String status, boolean alternate,
                 String previous, Integer port, String action) {}

    Claim claim() {
        // A cancellation can precede the first claim. Such a command has never run Docker.
        db.update("""
                update sandbox_commands set status='RETIRED',next_attempt=null
                where status='RETIRING' and engine_id is null and database_plans is null and result is null
                """);
        if (!Boolean.TRUE.equals(db.queryForObject(
                "select exists(select from sandbox_commands where next_attempt<=now())",Boolean.class))) return null;
        String engine = docker.run("info","--format","{{.ID}}");
        if (engine.isBlank()) throw new SandboxUnavailable();
        // Unassigned commands are visible only to members. An empty cluster is a configuration error.
        var rows = db.query("""
                select c.payload,c.status,c.alternate,p.payload,(p.result#>>'{payload,loopbackPort}')::integer,
                       c.rollout_action
                from sandbox_commands c left join sandbox_commands p on p.command_id=c.previous_command_id
                where c.next_attempt<=now() and
                (c.engine_id=? or (c.engine_id is null and c.status='PENDING' and (
                    exists(select from sandbox_cluster_members m join sandbox_nodes n using(engine_id)
                      where m.project_id=c.project_id and m.environment=c.environment and n.accepting and m.engine_id=?)
                    or not exists(select from sandbox_cluster_members m join sandbox_nodes n using(engine_id)
                      where m.project_id=c.project_id and m.environment=c.environment and n.accepting))))
                order by c.next_attempt limit 1 for update of c skip locked
                """, (rs,i) -> new Claim(engine,rs.getString(1),rs.getString(2),rs.getBoolean(3),
                        rs.getString(4),rs.getObject(5,Integer.class),rs.getString(6)),engine,engine);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    boolean reserve(Claim claim, GroupInfrastructureRequestedEvent cmd, Map<String,SandboxPolicy.Grant> grants) {
        boolean proxy = cmd.workloads().values().stream().anyMatch(w -> w.visibility()==ServiceDefinition.Visibility.PUBLIC);
        int memory = proxy ? 128 : 0;
        int cpu = proxy ? 250 : 0;
        for (var grant : grants.values()) {
            memory += grant.memoryMb() + (grant.secrets().isEmpty() ? 0 : 32);
            cpu += grant.cpuMillis() + (grant.secrets().isEmpty() ? 0 : 50);
        }
        if (!"PENDING".equals(claim.status())) {
            var member = db.queryForList("""
                    select 1 from sandbox_commands c join sandbox_cluster_members m using(project_id,environment,engine_id)
                    where c.command_id=? and c.engine_id=? and c.reserved_memory_mb=? and c.reserved_cpu_millis=?
                    for share of m
                    """,cmd.commandId(),claim.engine(),memory,cpu);
            if (member.isEmpty()) throw new SandboxPolicy.Denied("CLUSTER_DENIED");
            return true;
        }

        // Lock in a stable order across projects, then read current usage under READ COMMITTED.
        var nodes = db.queryForList("""
                select n.engine_id,n.memory_mb,n.cpu_millis from sandbox_nodes n join sandbox_cluster_members m using(engine_id)
                join sandbox_commands c on c.project_id=m.project_id and c.environment=m.environment
                where c.command_id=? and (c.engine_id=n.engine_id or (c.engine_id is null and n.accepting))
                  and (c.previous_command_id is null or n.accepting)
                order by n.engine_id for update of n for share of m
                """,cmd.commandId());
        if (nodes.isEmpty()) throw new SandboxPolicy.Denied("CLUSTER_DENIED");
        nodes.sort(java.util.Comparator.comparing(node -> !claim.engine().equals(node.get("engine_id"))));
        for (var node : nodes) {
            var engine = node.get("engine_id");
            int reserved = db.update("""
                    update sandbox_commands set engine_id=?,reserved_memory_mb=?,reserved_cpu_millis=?
                    where command_id=? and (engine_id is null or engine_id=?) and
                    (select coalesce(sum(reserved_memory_mb),0)+?<=? and coalesce(sum(reserved_cpu_millis),0)+?<=?
                     from sandbox_commands where engine_id=? and command_id<>? and
                     status in ('PENDING','STAGING','PREPARED','RETIRING'))
                    """,engine,memory,cpu,cmd.commandId(),engine,memory,node.get("memory_mb"),
                    cpu,node.get("cpu_millis"),engine,cmd.commandId());
            if (reserved == 1) return claim.engine().equals(engine);
        }
        throw new SandboxPolicy.Denied("CLUSTER_CAPACITY");
    }
}
