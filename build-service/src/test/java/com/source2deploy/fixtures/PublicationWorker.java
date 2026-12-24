package com.source2deploy.fixtures;

import com.source2deploy.buildservice.BuildServiceApplication;
import com.source2deploy.buildservice.application.port.output.BuildRunner;
import com.source2deploy.buildservice.infrastructure.runner.ContainerRunner;
import com.source2deploy.event.build.BuildRequestedEvent;
import org.springframework.boot.SpringApplication;
import org.springframework.context.annotation.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;

/** Test JVM only. Pause after the real registry/DB operation until the parent kills this process. */
@Configuration
public class PublicationWorker {
    public static void main(String[] args) {
        new SpringApplication(BuildServiceApplication.class, PublicationWorker.class).run(args);
    }

    // Keep publications pending until a fresh production JVM starts its ordinary relay.
    @Bean
    static org.springframework.beans.factory.config.BeanFactoryPostProcessor holdRelay() {
        return factory -> ((org.springframework.beans.factory.support.BeanDefinitionRegistry) factory)
                .removeBeanDefinition("buildOutboxRelay");
    }

    @Bean
    @Primary
    BuildRunner pausingRunner(ContainerRunner delegate) {
        return new BuildRunner() {
            public String mode() { return delegate.mode(); }

            private void pause(String phase, Intent intent) {
                if (!phase.equals(System.getProperty("fixture.phase"))) return;
                try {
                    Files.writeString(Path.of(System.getProperty("fixture.marker")), intent.digest());
                    new CountDownLatch(1).await();
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            }

            public Image run(BuildRequestedEvent request, Context original) {
                Image image = delegate.run(request, new Context() {
                    public boolean active() { return original.active(); }
                    public void checkpoint() { original.checkpoint(); }
                    public void log(String step) { original.log(step); }
                    public Intent intent() { return original.intent(); }
                    public void beforePush(Intent intent) {
                        original.beforePush(intent);
                        pause("intent", intent);
                    }
                });
                pause("verified", original.intent());
                return image;
            }
        };
    }
}
