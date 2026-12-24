package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.GroupInfrastructureResultEvent;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

@Component
@ConditionalOnProperty(name = "release.sandbox.enabled", havingValue = "true")
class DockerSandbox implements SandboxRuntime {
    static final String PROXY = "haproxy@sha256:eec148bb95375dd4cc6392b0a6fa29923cbe176a617edbeda95aa65cf4886042";
    private static final SandboxPolicy.Grant PROXY_LIMITS = new SandboxPolicy.Grant(65534, 128, 250, Map.of());
    private final DockerCli docker;

    private final RuntimeSecrets secrets;
    private final RuntimeDatabase database;

    DockerSandbox(DockerCli docker, RuntimeSecrets secrets, RuntimeDatabase database) {
        this.docker = docker;
        this.secrets = secrets;
        this.database = database;
    }

    static String scope(GroupInfrastructureRequestedEvent cmd) {
        return "s2d-" + fingerprint(cmd.projectId() + "/" + cmd.environment());
    }

    static String network(GroupInfrastructureRequestedEvent cmd, boolean alternate) {
        return scope(cmd) + (alternate ? "-green" : "");
    }

    private static String fingerprint(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(UTF_8)).toString();
    }

    @Override
    public void preflight(GroupInfrastructureRequestedEvent cmd, Map<String, SandboxPolicy.Grant> grants) {
        grants.forEach((service,grant) -> {
            secrets.preflight(cmd,service,grant);
            if (grant.database()!=null) database.validate(cmd,service,grant);
        });
    }

    @Override
    public GroupInfrastructureResultEvent prepare(GroupInfrastructureRequestedEvent cmd, Map<String, SandboxPolicy.Grant> grants) {
        return prepareUpgrade(cmd,grants,scope(cmd),null,null);
    }

    @Override
    public GroupInfrastructureResultEvent prepareUpgrade(GroupInfrastructureRequestedEvent cmd,
            Map<String,SandboxPolicy.Grant> grants, String scope,
            GroupInfrastructureResultEvent.Stable previous, Integer existingPort) {
        var config = SandboxIngress.config(cmd.workloads());
        // Inspect everything before creating the first resource. Never pull an unreviewed tag.
        for (var entry : grants.entrySet()) {
            var image = docker.inspect("image", cmd.images().get(entry.getKey()));
            if (image == null) throw new SandboxUnavailable();
            if (!image.at("/Config/Volumes").isEmpty()) throw new SandboxPolicy.Denied("UNMANAGED_VOLUMES");

        }
        network(scope, true, scope);
        var containers = new TreeMap<String, String>();
        grants.forEach((name, grant) -> {
            var spec = cmd.workloads().get(name);
            var container = scope + "-" + name;
            var args = base(scope, container, grant);
            args.addAll(List.of("--label", "s2d.command=" + cmd.commandId(), "--network", scope,
                    "--network-alias", name, "--expose", Integer.toString(spec.port())));
            if (spec.readiness() != null) {
                args.addAll(List.of("--health-cmd", "wget -q --spider http://127.0.0.1:" + spec.port()
                                + spec.readiness().path() + " || exit 1",
                        "--health-interval", "5s", "--health-timeout", spec.readiness().timeoutSeconds() + "s",
                        "--health-retries", "3"));
            }
            if (!grant.secrets().isEmpty()) {
                secrets.materialize(cmd,name,grant);
                args.addAll(List.of("--mount",RuntimeSecrets.mount(cmd,name)));
            }
            if (grant.database()!=null) args.addAll(database.connect(cmd,name,grant,scope));
            args.add(cmd.images().get(name));
            var workload = ensure(container, scope, args, grant, false);
            if (!cmd.commandId().toString().equals(workload.at("/Config/Labels/s2d.command").asText())
                    || !cmd.images().get(name).equals(workload.at("/Config/Image").asText())
                    || workload.path("Mounts").size() != (grant.secrets().isEmpty() ? 0 : 1))
                throw new SandboxUnavailable();
            for (var mount : workload.path("Mounts")) {
                if (mount.path("RW").asBoolean(true) || !"/run/secrets".equals(mount.path("Destination").asText())
                        || !mount.path("Name").asText().equals(RuntimeSecrets.name(cmd,name)))
                    throw new SandboxUnavailable();
            }
            containers.put(name, container);
        });
        var port = previous == null ? ingress(scope,config) : existingPort;
        return new GroupInfrastructureResultEvent(cmd.commandId(), cmd.releaseGroupId(), cmd.manifestVersion(),
                cmd.projectId(), cmd.environment(), scope, port, containers, null, GroupInfrastructureResultEvent.targetsFor(cmd),previous);
    }

    private void network(String name, boolean internal, String scope) {
        var existing = docker.inspect("network", name);
        if (existing == null) {
            var args = new ArrayList<>(List.of("network", "create", "--driver", "bridge", "--label", "s2d.scope=" + scope));
            if (internal) args.add("--internal");
            args.add(name);
            docker.run(args.toArray(String[]::new));
            existing = docker.inspect("network", name);
        }
        if (existing == null || !scope.equals(existing.at("/Labels/s2d.scope").asText())
                || !"bridge".equals(existing.path("Driver").asText()) || existing.path("Internal").asBoolean() != internal)
            throw new SandboxUnavailable();
    }

    private ArrayList<String> base(String scope, String name, SandboxPolicy.Grant limits) {
        return new ArrayList<>(List.of("create", "--pull=never", "--name", name, "--label", "s2d.scope=" + scope,
                "--read-only", "--cap-drop", "ALL", "--security-opt", "no-new-privileges",
                "--tmpfs", "/tmp:rw,noexec,nosuid,size=32m", "--pids-limit", "256",
                "--user", limits.uid() + ":" + limits.uid(), "--memory", limits.memoryMb() + "m",
                "--cpus", BigDecimal.valueOf(limits.cpuMillis(), 3).toPlainString()));
    }

    private Integer ingress(String scope, String config) {
        var name = scope + "-ingress-proxy";
        if (config == null) {
            var previous = docker.inspect("container", name);
            if (previous != null && ownedProxy(previous, scope)) docker.run("rm", "-f", previous.path("Id").asText());
            return null;
        }
        var edge = scope + "-edge";
        network(edge, false, scope);
        var args = base(scope, name, PROXY_LIMITS);
        var data = Base64.getEncoder().encodeToString(config.getBytes(UTF_8));
        args.addAll(List.of("--network", edge, "--network", scope, "--publish", "127.0.0.1::8080",
                "--label", "s2d.proxy=true", "--label", "s2d.access=true", "--entrypoint", "sh", PROXY, "-ec",
                "echo " + data + " | base64 -d > /tmp/haproxy.cfg && exec haproxy -db -f /tmp/haproxy.cfg"));
        var proxy = ensure(name, scope, args, PROXY_LIMITS, true);
        if (!proxy.at("/State/Running").asBoolean()) {
            docker.run("start", proxy.path("Id").asText());
            proxy = docker.inspect("container", name);
        }
        if (proxy == null || !proxy.at("/State/Running").asBoolean()
                || !"127.0.0.1".equals(proxy.at("/NetworkSettings/Ports/8080~1tcp/0/HostIp").asText()))
            throw new SandboxUnavailable();
        return proxy.at("/NetworkSettings/Ports/8080~1tcp/0/HostPort").asInt();
    }

    private JsonNode ensure(String name, String scope, List<String> args, SandboxPolicy.Grant limits, boolean proxy) {
        var hash = fingerprint(String.join("\n", args));
        var existing = docker.inspect("container", name);
        if (existing != null && proxy && ownedProxy(existing, scope)
                && !hash.equals(existing.at("/Config/Labels/s2d.spec").asText())) {
            docker.run("rm", "-f", existing.path("Id").asText());
            existing = null;
        }
        if (existing == null) {
            args.addAll(1, List.of("--label", "s2d.spec=" + hash));
            docker.run(args.toArray(String[]::new));
            existing = docker.inspect("container", name);
        }
        if (existing == null || !hash.equals(existing.at("/Config/Labels/s2d.spec").asText()))
            throw new SandboxUnavailable();
        checkContainer(existing,scope,limits,proxy);
        return existing;
    }

    void checkContainer(JsonNode existing, String scope, SandboxPolicy.Grant limits, boolean proxy) {
        if (existing == null || !scope.equals(existing.at("/Config/Labels/s2d.scope").asText())
                || !existing.at("/NetworkSettings/Networks").has(scope)
                || existing.at("/NetworkSettings/Networks").size() != (proxy ? 2 : 1)
                || proxy && (!ownedProxy(existing, scope) || !existing.at("/NetworkSettings/Networks").has(scope + "-edge"))
                || !existing.at("/Config/User").asText().equals(limits.uid() + ":" + limits.uid())
                || existing.at("/HostConfig/Memory").asLong() != limits.memoryMb() * 1048576L
                || existing.at("/HostConfig/NanoCpus").asLong() != limits.cpuMillis() * 1000000L
                || existing.at("/HostConfig/PidsLimit").asInt() != 256
                || !existing.at("/HostConfig/ReadonlyRootfs").asBoolean()
                || !proxy && !existing.at("/HostConfig/PortBindings").isEmpty())
            throw new SandboxUnavailable();
    }

    private boolean ownedProxy(JsonNode container, String scope) {
        return scope.equals(container.at("/Config/Labels/s2d.scope").asText())
                && container.at("/Config/Labels/s2d.proxy").asBoolean();
    }

    @Override
    public void retire(GroupInfrastructureRequestedEvent cmd) {
        remove(cmd,List.of(),false,scope(cmd));
    }

    void retire(GroupInfrastructureRequestedEvent cmd, List<String> startOrder) {
        retire(cmd,startOrder,scope(cmd));
    }

    @Override
    public void retire(GroupInfrastructureRequestedEvent cmd, List<String> startOrder, String network) {
        remove(cmd,startOrder,true,network);
    }

    private void remove(GroupInfrastructureRequestedEvent cmd, List<String> startOrder, boolean verify, String scope) {
        var keys = new java.util.LinkedHashSet<>(startOrder.reversed());
        keys.addAll(cmd.workloads().keySet());
        boolean incomplete = false;
        for (var key : keys) {
            try {
                var previous = docker.inspect("container", scope + "-" + key);
                if (previous != null && scope.equals(previous.at("/Config/Labels/s2d.scope").asText())
                        && cmd.commandId().toString().equals(previous.at("/Config/Labels/s2d.command").asText()))
                    docker.run("rm", "-f", previous.path("Id").asText());
                if (verify && docker.inspect("container",scope + "-" + key) != null)
                    throw new SandboxUnavailable();
                if (!cmd.workloads().get(key).configRefs().isEmpty()) secrets.retire(cmd,key);
            } catch (SandboxUnavailable unavailable) {
                // Attempt the rest of the group even if one resource could not be safely removed.
                incomplete = true;
            }
        }
        if (incomplete) throw new SandboxUnavailable();
    }
}
