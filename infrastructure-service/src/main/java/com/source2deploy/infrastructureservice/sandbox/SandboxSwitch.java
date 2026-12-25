package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.ServiceDefinition.Visibility;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

import static java.nio.charset.StandardCharsets.US_ASCII;

/** Keep the edge binding and attach HAProxy to exactly one release network after cutover. */
final class SandboxSwitch {
    private final DockerCli docker;

    SandboxSwitch(DockerCli docker) {
        this.docker = docker;
    }

    void route(GroupInfrastructureRequestedEvent release, boolean alternate, Integer port) {
        if (SandboxIngress.config(release.workloads()) == null) return;
        if (port == null || port<1 || port>65535) throw new SandboxUnavailable();
        var scope = DockerSandbox.scope(release);
        var target = DockerSandbox.network(release,alternate);
        var source = DockerSandbox.network(release,!alternate);
        var edge = scope + "-edge";
        var proxy = docker.inspect("container",scope+"-ingress-proxy");
        var networks = checkProxy(proxy,scope,port);
        if (!networks.contains(edge) || !Set.of(edge,source,target).containsAll(networks))
            throw new SandboxUnavailable();
        var id = proxy.path("Id").asText();
        var bridge = docker.inspect("network",target);
        if (bridge==null || !bridge.path("Internal").asBoolean()
                || !target.equals(bridge.at("/Labels/s2d.scope").asText())) throw new SandboxUnavailable();

        // A crash after either operation leaves a state that the same decision can reconcile.
        if (!networks.contains(target)) docker.run("network","connect",target,id);
        if (networks.contains(source)) docker.run("network","disconnect",source,id);
        if (!Set.of(edge,target).equals(checkProxy(docker.inspect("container",id),scope,port)))
            throw new SandboxUnavailable();

        var deadline = System.nanoTime()+Duration.ofSeconds(20).toNanos();
        for (var service : release.workloads().entrySet()) {
            if (service.getValue().visibility()!=Visibility.PUBLIC) continue;
            String path = service.getValue().readiness().path();
            while (!probe(port,service.getKey(),path)) {
                if (System.nanoTime()>=deadline) throw new SandboxUnavailable();
                try {
                    Thread.sleep(250);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new SandboxUnavailable();
                }
            }
        }
    }

    private Set<String> checkProxy(JsonNode proxy, String scope, int port) {
        if (proxy==null || !proxy.at("/State/Running").asBoolean()
                || !scope.equals(proxy.at("/Config/Labels/s2d.scope").asText())
                || !proxy.at("/Config/Labels/s2d.proxy").asBoolean()
                || !DockerSandbox.PROXY.equals(proxy.at("/Config/Image").asText())
                || !"127.0.0.1".equals(proxy.at("/NetworkSettings/Ports/8080~1tcp/0/HostIp").asText())
                || proxy.at("/NetworkSettings/Ports/8080~1tcp/0/HostPort").asInt()!=port)
            throw new SandboxUnavailable();
        var networks = new HashSet<String>();
        proxy.at("/NetworkSettings/Networks").fieldNames().forEachRemaining(networks::add);
        return networks;
    }

    private boolean probe(int port, String key, String path) {
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1",port),1000);
            socket.setSoTimeout(1500);
            socket.getOutputStream().write(("GET "+path+" HTTP/1.1\r\nHost: "+key+".localhost:"+port
                    +"\r\nConnection: close\r\n\r\n").getBytes(US_ASCII));
            return new String(socket.getInputStream().readNBytes(13),US_ASCII).matches("HTTP/1[.][01] 2[0-9]{2} ");
        } catch (IOException unavailable) {
            return false;
        }
    }
}
