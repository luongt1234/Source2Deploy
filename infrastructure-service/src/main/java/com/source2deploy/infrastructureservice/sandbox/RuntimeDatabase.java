package com.source2deploy.infrastructureservice.sandbox;

import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Component
@ConditionalOnProperty(name = "release.sandbox.enabled",havingValue = "true")
class RuntimeDatabase {
    static final String CLIENT = "postgres@sha256:f2f98726820d0342055351c6e9d36e705f5bfffb3dd53ff556325114b08afb6d";
    private final DockerCli docker;
    private final SandboxDatabaseTargets targets;

    RuntimeDatabase(DockerCli docker, SandboxDatabaseTargets targets) {
        this.docker = docker;
        this.targets = targets;
    }

    SandboxDatabaseTargets.Target validate(GroupInfrastructureRequestedEvent cmd, String key, SandboxPolicy.Grant grant) {
        var target = targets.resolve(cmd.projectId(),cmd.environment(),key,grant.database());
        if (!grant.secrets().containsKey("PGPASSFILE") || target.containerId()==null
                || !target.containerId().matches("[0-9a-f]{64}")
                || !Set.of("localhost","127.0.0.1").contains(target.host())) throw denied();
        var container = docker.inspect("container",target.containerId());
        if (container == null || !target.containerId().equals(container.path("Id").asText())
                || !container.at("/State/Running").asBoolean()) throw new SandboxUnavailable();
        var bindings = container.at("/NetworkSettings/Ports/5432~1tcp");
        if (bindings.size()==1 && bindings.at("/0/HostPort").asInt()==target.port()
                && "127.0.0.1".equals(bindings.at("/0/HostIp").asText())) return target;
        throw denied();
    }

    List<String> connect(GroupInfrastructureRequestedEvent cmd, String key, SandboxPolicy.Grant grant) {
        return connect(cmd,key,grant,DockerSandbox.scope(cmd));
    }

    List<String> connect(GroupInfrastructureRequestedEvent cmd, String key, SandboxPolicy.Grant grant, String network) {
        var target = validate(cmd,key,grant);
        String alias = "s2d-db-" + grant.uid();
        var before = docker.inspect("container",target.containerId());
        if (before==null) throw new SandboxUnavailable();
        if (!before.at("/NetworkSettings/Networks").has(network)) {
            docker.run("network","connect","--alias",alias,network,target.containerId());
        }
        var current = docker.inspect("container",target.containerId());
        if (current == null) throw new SandboxUnavailable();
        var endpoint = current.at("/NetworkSettings/Networks").path(network);
        if (endpoint.path("IPAddress").asText().isBlank())
            throw denied();
        boolean matched = false;
        for (var item : endpoint.path("Aliases")) if (alias.equals(item.asText())) matched = true;
        if (!matched) throw denied();

        var env = List.of("--env","PGHOST="+alias,"--env","PGHOSTADDR="+endpoint.path("IPAddress").asText(),
                "--env","PGPORT=5432",
                "--env","PGDATABASE="+target.databaseName(),"--env","PGUSER="+target.runtimeRole(),
                "--env","PGPASSFILE=/run/secrets/PGPASSFILE/value","--env","PGCONNECT_TIMEOUT=5");
        var args = new ArrayList<>(List.of("run","--rm","--pull=never","--read-only","--network",network,
                "--user",grant.uid()+":"+grant.uid(),"--security-opt=no-new-privileges","--cap-drop=ALL",
                "--memory=128m","--pids-limit=32","--cpus=0.25","--log-driver=none",
                "--mount",RuntimeSecrets.mount(cmd,key),"--entrypoint","sh"));
        args.addAll(env);
        // A server configured for trust authentication must not pass the password check.
        args.addAll(List.of(CLIENT,"-ec",
                "if PGPASSFILE=/dev/null psql -XAtw -c 'select 1' >/dev/null 2>&1; then exit 1; fi; "
                + "exec psql -XAtw -v ON_ERROR_STOP=1 -c 'select current_database(),current_user,inet_server_addr(),"
                + "has_schema_privilege($$s2d_app$$,$$USAGE$$),has_schema_privilege($$s2d_meta$$,$$USAGE$$)'"));
        String expected = target.databaseName()+"|"+target.runtimeRole()+"|"+endpoint.path("IPAddress").asText()+"|t|f";
        try {
            if (!expected.equals(docker.run(args.toArray(String[]::new)))) throw denied();
        } catch (SandboxUnavailable failed) {
            throw denied();
        }
        return env;
    }

    private SandboxPolicy.Denied denied() {
        return new SandboxPolicy.Denied("DATABASE_RUNTIME_DENIED");
    }
}
