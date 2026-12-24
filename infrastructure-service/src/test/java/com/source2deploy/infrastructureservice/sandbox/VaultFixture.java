package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

final class VaultFixture extends GenericContainer<VaultFixture> {
    private final String root = UUID.randomUUID().toString();

    VaultFixture() {
        super("hashicorp/vault@sha256:4e33b126a59c0c333b76fb4e894722462659a6bec7c48c9ee8cea56fccfd2569");
        withEnv("VAULT_DEV_ROOT_TOKEN_ID",root);
        withEnv("VAULT_DEV_LISTEN_ADDRESS","0.0.0.0:8200");
        withEnv("SKIP_SETCAP","true");
        withExposedPorts(8200);
        waitingFor(Wait.forHttp("/v1/sys/health").forPort(8200));
    }

    String endpoint() { return "http://" + getHost() + ":" + getMappedPort(8200); }

    VaultSecrets setup(Path directory,UUID project) throws Exception {
        var policy = "path \"secret/data/s2d/" + project + "/test/api/*\" { capabilities = [\"read\"] }";
        var result = execInContainer("sh","-ec","export VAULT_ADDR=http://127.0.0.1:8200 VAULT_TOKEN=$VAULT_DEV_ROOT_TOKEN_ID; "
                + "echo '" + policy + "' | vault policy write runtime - >/dev/null; vault token create -policy=runtime -field=token");
        if (result.getExitCode()!=0) throw new AssertionError("Could not provision Vault policy");
        Files.writeString(directory.resolve("writer.token"),root);
        var readers = Files.createDirectories(directory.resolve("readers").resolve(project.toString()).resolve("test"));
        Files.writeString(readers.resolve("api.token"),result.getStdout().strip());
        Files.writeString(readers.resolve("worker.token"),result.getStdout().strip());
        return new VaultSecrets(new ObjectMapper(),endpoint(),directory.resolve("readers").toString());
    }
}
