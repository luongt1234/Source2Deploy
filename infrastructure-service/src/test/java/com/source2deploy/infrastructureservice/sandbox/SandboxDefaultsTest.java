package com.source2deploy.infrastructureservice.sandbox;

import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent.Workload;
import com.source2deploy.event.manifest.ServiceDefinition.Visibility;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class SandboxDefaultsTest {
    @Test
    void noKafkaOrDockerWorkerWithoutExplicitOptIn() {
        new ApplicationContextRunner()
                .withUserConfiguration(DockerCli.class, DockerSandbox.class, SandboxPolicy.class, SandboxWorker.class)
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(SandboxWorker.class)
                        .doesNotHaveBean(DockerCli.class).doesNotHaveBean(SandboxRuntime.class)
                        .doesNotHaveBean(SandboxPolicy.class));
    }

    @Test
    void serviceLimitIsCheckedBeforeReadingPermissions() {
        var project = UUID.randomUUID();
        var images = new HashMap<String, String>();
        var workloads = new HashMap<String, Workload>();
        for (int i = 1; i <= 21; i++) {
            var key = "api-" + i;
            images.put(key, "localhost:5000/source2deploy/" + project + "/" + key + "@sha256:" + "1".repeat(64));
            workloads.put(key, new Workload(8080, Visibility.INTERNAL, null, Map.of()));
        }
        var cmd = new GroupInfrastructureRequestedEvent(UUID.randomUUID(), UUID.randomUUID(), 1, project,
                "test", images, workloads);
        var db = mock(JdbcTemplate.class);
        var policy = new SandboxPolicy(db, "localhost:5000/source2deploy");
        assertThat(assertThrows(SandboxPolicy.Denied.class, () -> policy.authorize(cmd)))
                .hasMessage("QUOTA_EXCEEDED");
        verifyNoInteractions(db);
    }
}
