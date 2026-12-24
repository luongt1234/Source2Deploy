package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.ServiceDefinition.Visibility;
import com.source2deploy.event.runtime.GroupRuntimeSample;
import com.source2deploy.event.runtime.GroupRuntimeSample.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.*;

@Component
@ConditionalOnProperty(name = "release.sandbox.enabled", havingValue = "true")
class DockerTelemetry {
    private final DockerCli docker;
    private final ObjectMapper json;

    DockerTelemetry(DockerCli docker, ObjectMapper json) {
        this.docker = docker;
        this.json = json;
    }

    GroupRuntimeSample collect(GroupInfrastructureRequestedEvent cmd, boolean alternate, Instant from, Instant until) {
        var network = DockerSandbox.network(cmd,alternate);
        var containers = new TreeMap<String,JsonNode>();
        var services = new TreeMap<String,Service>();
        for (var key : cmd.workloads().keySet()) {
            var node = docker.inspect("container",network+"-"+key);
            if (node==null || !network.equals(node.at("/Config/Labels/s2d.scope").asText())
                    || !cmd.commandId().toString().equals(node.at("/Config/Labels/s2d.command").asText())
                    || !cmd.images().get(key).equals(node.at("/Config/Image").asText())
                    || !node.path("Id").asText().matches("[0-9a-f]{64}")) {
                services.put(key,new Service(cmd.images().get(key),State.UNAVAILABLE,Health.UNKNOWN,
                        null,null,null,null,null,List.of(),true));
            } else containers.put(key,node);
        }

        var usage = stats(containers.values());
        var window = new RuntimeMeasurements(from,until);
        String access = accessLogs(cmd,from,until);
        containers.forEach((key,node) -> {
            var state = parseState(node.at("/State/Status").asText());
            var health = switch (node.at("/State/Health/Status").asText()) {
                case "healthy" -> Health.HEALTHY;
                case "starting" -> Health.STARTING;
                case "unhealthy" -> Health.UNHEALTHY;
                default -> Health.NONE;
            };
            String id = node.path("Id").asText();
            var resources = usage.get(id);
            boolean partial = state==State.RUNNING && resources==null;
            List<Log> logs = List.of();
            if (state!=State.CREATED) {
                try {
                    var lines = window.logs(logs(id,from,until,51));
                    logs = lines.lines();
                    partial |= lines.partial();
                } catch (SandboxUnavailable missing) {
                    partial = true;
                }
            }
            Counts ingress = null;
            if (cmd.workloads().get(key).visibility()==Visibility.PUBLIC) {
                var address = node.at("/NetworkSettings/Networks").path(network).path("IPAddress").asText();
                if (access!=null && !address.isBlank()) {
                    var traffic = window.traffic(access,key,address);
                    ingress = traffic.counts();
                    partial |= traffic.partial();
                } else partial = true;
            }
            var probes = node.at("/State/Health/Log");
            if (probes.isArray() && probes.size()>=5) {
                try {
                    partial |= Instant.parse(probes.get(0).path("End").asText()).isAfter(from);
                } catch (java.time.DateTimeException malformed) {
                    partial = true;
                }
            }
            services.put(key,new Service(cmd.images().get(key),state,health,
                    resources==null ? null : resources.cpu(),resources==null ? null : resources.bytes(),
                    node.path("RestartCount").asInt(),ingress,probes.isArray() ? window.probes(probes) : null,logs,partial));
        });
        return new GroupRuntimeSample(cmd.commandId(),cmd.releaseGroupId(),cmd.projectId(),cmd.environment(),
                cmd.manifestVersion(),from,until,services);
    }

    private String accessLogs(GroupInfrastructureRequestedEvent cmd, Instant from, Instant until) {
        if (cmd.workloads().values().stream().noneMatch(w -> w.visibility()==Visibility.PUBLIC)) return null;
        try {
            var scope = DockerSandbox.scope(cmd);
            var proxy = docker.inspect("container",scope+"-ingress-proxy");
            if (proxy==null || !proxy.at("/Config/Labels/s2d.proxy").asBoolean()
                    || !scope.equals(proxy.at("/Config/Labels/s2d.scope").asText())
                    || !DockerSandbox.PROXY.equals(proxy.at("/Config/Image").asText())
                    || !proxy.at("/Config/Labels/s2d.access").asBoolean()
                    || !proxy.path("Id").asText().matches("[0-9a-f]{64}")) return null;
            return logs(proxy.path("Id").asText(),from,until,2000);
        } catch (SandboxUnavailable unavailable) {
            return null;
        }
    }

    private String logs(String id, Instant from, Instant until, int limit) {
        return docker.run("logs","--timestamps","--since",from.toString(),"--until",until.toString(),
                "--tail",Integer.toString(limit),id);
    }

    private Map<String,RuntimeMeasurements.Usage> stats(Collection<JsonNode> containers) {
        var args = new ArrayList<>(List.of("stats","--no-stream","--no-trunc","--format","{{json .}}"));
        for (var node : containers)
            if (node.at("/State/Running").asBoolean()) args.add(node.path("Id").asText());
        var usage = new HashMap<String,RuntimeMeasurements.Usage>();
        if (args.size()==5) return usage; // docker stats with no IDs would inspect the entire host.
        try {
            for (String line : docker.run(args.toArray(String[]::new)).lines().toList()) {
                var row = json.readTree(line);
                if (row!=null) usage.put(row.path("ID").asText(),RuntimeMeasurements.usage(row));
            }
        } catch (SandboxUnavailable | com.fasterxml.jackson.core.JsonProcessingException invalid) {
            // Preserve the other signals. Never log a raw Docker response.
        }
        return usage;
    }

    private State parseState(String value) {
        try {
            return State.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException unknown) {
            return State.UNAVAILABLE;
        }
    }
}
