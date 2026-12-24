package com.source2deploy.buildservice.infrastructure.runner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.buildservice.application.port.output.BuildRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SignedPublisherTest {
    @TempDir Path root;

    @Test
    void enforcesProjectCredentialIsolationAndTransport() throws Exception {
        var project = UUID.randomUUID();
        var keys = Files.createDirectory(root.resolve("keys"));
        var signer = new SignedPublisher(new ObjectMapper(),keys,root.resolve("out"),"test-cache");
        Files.writeString(keys.resolve(project + ".basic"),"writer:fixture");
        assertFalse(signer.credentials(URI.create("https://registry.test"),project).isBlank());
        assertThrows(BuildRunner.Failure.class,()->signer.credentials(URI.create("http://registry.test"),project));
        var denied = assertThrows(BuildRunner.Failure.class,()->signer.credentials(
                URI.create("https://registry.test"),UUID.randomUUID()));
        assertEquals("REGISTRY_ACCESS_DENIED",denied.getMessage());
        assertFalse(denied.retryable);
    }

    @Test
    void keysCannotBeInEvidenceDirectoryAndVolumeIsNotAnArbitraryMount() {
        assertThrows(IllegalArgumentException.class,()->new SignedPublisher(new ObjectMapper(),
                root.resolve("keys"),root,"test-cache"));
        assertThrows(IllegalArgumentException.class,()->new SignedPublisher(new ObjectMapper(),
                root.resolve("keys"),root.resolve("out"),"bad,volume"));
    }

    @Test
    void partialOrNetworkedSigningConfigurationCannotStart() {
        var config = new RunnerConfiguration();
        ReflectionTestUtils.setField(config,"signing",root.resolve("keys").toString());
        var endpoint = URI.create("https://registry.test");
        assertThrows(IllegalArgumentException.class,()->config.containerRunner(null,new ObjectMapper(),
                "isolated",endpoint,"bucket","","source2deploy",""));
        ReflectionTestUtils.setField(config,"evidence",root.resolve("out").toString());
        ReflectionTestUtils.setField(config,"cache","test-cache");
        assertThrows(IllegalArgumentException.class,()->config.containerRunner(null,new ObjectMapper(),
                "local",endpoint,"bucket","","source2deploy",""));
        assertEquals("isolated",config.containerRunner(null,new ObjectMapper(),
                "isolated",endpoint,"bucket","","source2deploy","").mode());
    }
}
