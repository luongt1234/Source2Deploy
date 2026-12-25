package com.source2deploy.infrastructureservice.sandbox;

import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent.Workload;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.ServiceDefinition.Visibility;

import java.util.Map;
import java.util.TreeMap;

final class SandboxIngress {
    private SandboxIngress() {}

    static void checkUpgrade(GroupInfrastructureRequestedEvent previous, GroupInfrastructureRequestedEvent next) {
        if (next.workloads().values().stream().anyMatch(w -> w.requires()==null
                || w.visibility()==Visibility.PUBLIC && w.readiness()==null)
                || !java.util.Objects.equals(config(previous.workloads()),config(next.workloads())))
            throw new SandboxPolicy.Denied("INCOMPATIBLE_INGRESS");
    }

    static String config(Map<String, Workload> workloads) {
        StringBuilder config = new StringBuilder("""
                global
                  maxconn 256
                  log stdout format raw local0
                defaults
                  mode http
                  timeout connect 2s
                  timeout client 10s
                  timeout server 10s
                resolvers docker
                  nameserver dns 127.0.0.11:53
                  resolve_retries 2
                  timeout resolve 1s
                  timeout retry 1s
                  hold valid 1s
                  hold nx 1s
                frontend http
                  bind :8080
                  log global
                  log-format "s2d-http %b %si %ST %Ta"
                """);
        var backends = new StringBuilder();
        new TreeMap<>(workloads).forEach((name, spec) -> {
            if (spec.visibility() != Visibility.PUBLIC) return;
            config.append("  use_backend app_").append(name)
                    .append(" if { hdr(host),field(1,:) -i ").append(name).append(".localhost }\n");
            backends.append("backend app_").append(name).append('\n');
            if (spec.readiness() != null)
                backends.append("  option httpchk GET ").append(spec.readiness().path()).append('\n');
            backends.append("  server app ").append(name).append(':').append(spec.port())
                    .append(" check inter 1s rise 1 resolvers docker init-addr none resolve-prefer ipv4\n");
        });
        if (backends.isEmpty()) return null;
        return config.append("  default_backend denied\nbackend denied\n  http-request deny deny_status 403\n")
                .append(backends).toString();
    }
}
