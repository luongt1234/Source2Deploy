package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class VaultSecretsTest {
    @TempDir Path root;

    @Test
    void restrictsTokenDestinationAndKeyPaths() throws Exception {
        var project = UUID.randomUUID();
        var version = UUID.randomUUID();
        var ref = new VaultSecrets.Ref(project,"test","api","TOKEN",version);
        var directory = Files.createDirectories(root.resolve(project.toString()).resolve("test"));
        Files.writeString(directory.resolve("api.token"),"fixture");
        for (String url : new String[]{"","http://vault.example.test","https://user@localhost",
                "https://localhost/v1","https://localhost?x=1","https://localhost#fragment"}) {
            var store = new VaultSecrets(new ObjectMapper(),url,root.toString());
            assertEquals("SECRET_DENIED",assertThrows(SandboxPolicy.Denied.class,()->store.read(ref)).getMessage());
        }
        for (String value : new String[]{"..","../test","bad/key","%2f","."}) {
            assertThrows(SandboxPolicy.Denied.class,()->new VaultSecrets.Ref(project,value,"api","TOKEN",version));
            assertThrows(SandboxPolicy.Denied.class,()->new VaultSecrets.Ref(project,"test",value,"TOKEN",version));
            assertThrows(SandboxPolicy.Denied.class,()->new VaultSecrets.Ref(project,"test","api",value,version));
        }
    }

    @Test
    void enforcesSizeLimitsBeforeSending() {
        var ref = new VaultSecrets.Ref(UUID.randomUUID(),"test","api","TOKEN",UUID.randomUUID());
        var store = new VaultSecrets(new ObjectMapper(),"https://localhost",root.toString());
        for (int length : new int[]{0,65537})
            assertThrows(SandboxPolicy.Denied.class,()->store.copyAndVerify(ref,new byte[length],root.resolve("writer")));
    }
}
