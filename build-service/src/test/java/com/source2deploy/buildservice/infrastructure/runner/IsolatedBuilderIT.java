package com.source2deploy.buildservice.infrastructure.runner;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.buildservice.application.port.output.BuildRunner;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.testcontainers.containers.GenericContainer;

class IsolatedBuilderIT {
    @Test
    void offlineBuildPublishesFromScratchAndExcludesSecrets(@TempDir Path dir) throws Exception {
        var context = mock(BuildRunner.Context.class);
        when(context.active()).thenReturn(true);
        var intent = new AtomicReference<BuildRunner.Intent>();
        when(context.intent()).thenAnswer(call -> intent.get());
        doAnswer(call -> { intent.set(call.getArgument(0)); return null; }).when(context).beforePush(any());
        var src = Files.createDirectory(dir.resolve("src"));
        Files.writeString(src.resolve(".env"), "CANARY");
        Files.writeString(src.resolve("data"), "safe");
        var file = Files.writeString(src.resolve("Dockerfile"), "FROM scratch\nCOPY data /data\n");
        var tar = dir.resolve("output.tar");
        var recipe = new DockerRecipe(src, file);
        var logs = IsolatedBuilder.build(recipe, tar, context, Map.of());
        try (var registry = new GenericContainer<>("registry:2").withExposedPorts(5000)) {
            registry.start();
            var endpoint = URI.create("http://localhost:" + registry.getMappedPort(5000));
            var image = new OciRegistry(new ObjectMapper(), endpoint, null)
                    .publish(tar, "offline", "test", context, logs);
            assertEquals(intent.get().digest(), image.digest());
        }
        Files.writeString(file, "FROM scratch\nCOPY .env /leaked\n");
        assertThrows(BuildRunner.Failure.class, () -> IsolatedBuilder.build(recipe, tar, context, Map.of()));
    }
}
