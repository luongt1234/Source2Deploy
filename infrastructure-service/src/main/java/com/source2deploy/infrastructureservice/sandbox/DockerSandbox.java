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

    DockerSandbox(DockerCli docker) {
        this.docker = docker;
    }

    static String scope(GroupInfrastructureRequestedEvent cmd) {
        return "s2d-" + fingerprint(cmd.projectId() + "/" + cmd.environment());
    }

    private static String fingerprint(String value) {
        return UUID.nameUUIDFromBytes(value.getBytes(UTF_8)).toString();
    }

    @Override
    public GroupInfrastructureResultEvent prepare(GroupInfrastructureRequestedEvent cmd, Map<String, SandboxPolicy.Grant> grants) {
        var scope = scope(cmd);
        var config = SandboxIngress.config(cmd.workloads());
        // Inspect everything before creating the first resource. Never pull an unreviewed tag.
        for (var entry : grants.entrySet()) {
            var image = docker.inspect("image", cmd.images().get(entry.getKey()));
            if (image == null) throw new SandboxUnavailable();
            if (!image.at("/Config/Volumes").isEmpty()) throw new SandboxPolicy.Denied("UNMANAGED_VOLUMES");
            for (var version : entry.getValue().secrets().values()) {
                var volume = docker.inspect("volume", "s2d-secret-" + version);
                if (volume == null || !scope.equals(volume.at("/Labels/s2d.scope").asText())
                        || !entry.getKey().equals(volume.at("/Labels/s2d.service").asText())
                        || !"local".equals(volume.path("Driver").asText()) || !volume.path("Options").isEmpty())
                    throw new SandboxPolicy.Denied("SECRET_DENIED");
            }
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
            grant.secrets().forEach((key, version) -> args.addAll(List.of("--mount",
                    "type=volume,src=s2d-secret-" + version + ",dst=/run/secrets/" + key + ",readonly,volume-nocopy")));
            args.add(cmd.images().get(name));
            var workload = ensure(container, scope, args, grant, false);
            if (!cmd.commandId().toString().equals(workload.at("/Config/Labels/s2d.command").asText())
                    || !cmd.images().get(name).equals(workload.at("/Config/Image").asText())
                    || workload.path("Mounts").size() != grant.secrets().size())
                throw new SandboxUnavailable();
            for (var mount : workload.path("Mounts")) {
                var path = mount.path("Destination").asText();
                var key = path.substring(path.lastIndexOf('/') + 1);
                if (mount.path("RW").asBoolean(true) || !path.equals("/run/secrets/" + key)
                        || !grant.secrets().containsKey(key)
                        || !mount.path("Name").asText().equals("s2d-secret-" + grant.secrets().get(key)))
                    throw new SandboxUnavailable();
            }
            containers.put(name, container);
        });
        var port = ingress(scope, config);
        return new GroupInfrastructureResultEvent(cmd.commandId(), cmd.releaseGroupId(), cmd.manifestVersion(),
                cmd.projectId(), cmd.environment(), scope, port, containers, null);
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
                "--label", "s2d.proxy=true", "--entrypoint", "sh", PROXY, "-ec",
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
        if (existing == null || !scope.equals(existing.at("/Config/Labels/s2d.scope").asText())
                || !hash.equals(existing.at("/Config/Labels/s2d.spec").asText())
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
        return existing;
    }

    private boolean ownedProxy(JsonNode container, String scope) {
        return scope.equals(container.at("/Config/Labels/s2d.scope").asText())
                && container.at("/Config/Labels/s2d.proxy").asBoolean();
    }

    @Override
    public void retire(GroupInfrastructureRequestedEvent cmd) {
        var scope = scope(cmd);
        for (var key : cmd.workloads().keySet()) {
            var previous = docker.inspect("container", scope + "-" + key);
            if (previous == null) continue;
            if (scope.equals(previous.at("/Config/Labels/s2d.scope").asText())
                    && cmd.commandId().toString().equals(previous.at("/Config/Labels/s2d.command").asText()))
                docker.run("rm", "-f", previous.path("Id").asText());
        }
    }
}
