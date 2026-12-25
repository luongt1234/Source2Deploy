package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.UUID;

@Component
@ConditionalOnProperty(name = "release.sandbox.enabled", havingValue = "true")
class RuntimeSecrets {
    static final String HELPER = "python@sha256:3ed2b2d6f92e4b4fce1ae0ea0e6759f05799626387ec288962e947565ab7d3dc";
    private final DockerCli docker;
    private final VaultSecrets vault;

    RuntimeSecrets(DockerCli docker, VaultSecrets vault) {
        this.docker = docker;
        this.vault = vault;
    }

    static String name(GroupInfrastructureRequestedEvent cmd, String service) {
        return "s2d-secrets-" + cmd.commandId() + "-" + service;
    }

    static String mount(GroupInfrastructureRequestedEvent cmd, String service) {
        return "type=volume,src=" + name(cmd,service) + ",dst=/run/secrets,readonly,volume-nocopy";
    }

    void preflight(GroupInfrastructureRequestedEvent cmd, String service, SandboxPolicy.Grant grant) {
        if (grant.secrets().size() > 16) throw VaultSecrets.denied();
        grant.secrets().forEach((key,version) -> Arrays.fill(vault.read(ref(cmd,service,key,version)),(byte)0));
    }

    private VaultSecrets.Ref ref(GroupInfrastructureRequestedEvent cmd, String service, String key, UUID version) {
        return new VaultSecrets.Ref(cmd.projectId(),cmd.environment(),service,key,version);
    }

    void materialize(GroupInfrastructureRequestedEvent cmd, String service, SandboxPolicy.Grant grant) {
        if (grant.secrets().isEmpty()) return;
        var name = name(cmd,service);
        String label = "s2d.command=" + cmd.commandId();
        String user = grant.uid() + ":" + grant.uid();
        String opts = "size=2m,uid=" + grant.uid() + ",gid=" + grant.uid() + ",mode=0700,nodev,nosuid,noexec";
        var volume = docker.inspect("volume",name);
        if (volume == null) {
            docker.run("volume","create","--driver","local","--label",label,"--opt","type=tmpfs",
                    "--opt","device=tmpfs","--opt","o="+opts,name);
            volume = docker.inspect("volume",name);
        }
        if (volume == null || !cmd.commandId().toString().equals(volume.at("/Labels/s2d.command").asText())
                || !"local".equals(volume.path("Driver").asText()) || volume.path("Options").size()!=3
                || !"tmpfs".equals(volume.at("/Options/type").asText())
                || !"tmpfs".equals(volume.at("/Options/device").asText())
                || !opts.equals(volume.at("/Options/o").asText())) throw VaultSecrets.denied();

        // The volume stays mounted while the workload is still stopped. Losing the holder is recoverable.
        var holder = docker.inspect("container",name);
        if (holder == null) {
            docker.run("create","--name",name,"--pull=never","--network=none","--user",user,"--label",label,
                    "--read-only","--security-opt=no-new-privileges","--cap-drop=ALL","--memory=32m","--pids-limit=16",
                    "--cpus=0.05","--log-driver=none","--mount","type=volume,src="+name+",dst=/secrets,volume-nocopy",
                    "--entrypoint","sleep",HELPER,"infinity");
            holder = docker.inspect("container",name);
        }
        if (!owned(holder,cmd) || !HELPER.equals(holder.at("/Config/Image").asText())
                || !"none".equals(holder.at("/HostConfig/NetworkMode").asText())
                || !user.equals(holder.at("/Config/User").asText()) || holder.path("Mounts").size()!=1
                || !name.equals(holder.at("/Mounts/0/Name").asText())
                || !"/secrets".equals(holder.at("/Mounts/0/Destination").asText())) throw VaultSecrets.denied();
        var id = holder.path("Id").asText();
        if (!holder.at("/State/Running").asBoolean()) docker.run("start",id);
        grant.secrets().forEach((key,version) -> {
            var bytes = vault.read(ref(cmd,service,key,version));
            try {
                // key is a validated environment variable name, passed as a separate positional parameter.
                docker.supply(bytes,"exec","-i",id,"sh","-ec",
                        "umask 077; mkdir -p /secrets/$1; cd /secrets/$1; " +
                        "if test -e value; then cmp -s value -; else cat > next; chmod 400 next; mv next value; fi",
                        "provision",key);
                docker.supply(bytes,"exec","-i",id,"cmp","-s","/secrets/"+key+"/value","-");
            } finally {
                Arrays.fill(bytes,(byte)0);
            }
        });
    }

    private boolean owned(JsonNode container, GroupInfrastructureRequestedEvent cmd) {
        return container!=null && cmd.commandId().toString().equals(container.at("/Config/Labels/s2d.command").asText());
    }

    void retire(GroupInfrastructureRequestedEvent cmd, String service) {
        var name = name(cmd,service);
        var holder = docker.inspect("container",name);
        if (owned(holder,cmd)) docker.run("rm","-f",holder.path("Id").asText());
        var volume = docker.inspect("volume",name);
        if (volume!=null && cmd.commandId().toString().equals(volume.at("/Labels/s2d.command").asText()))
            docker.run("volume","rm",name);
    }
}
