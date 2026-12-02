package com.source2deploy.buildservice.infrastructure.configuration;

import com.source2deploy.buildservice.application.port.output.RegistryEventPublisherPort;
import com.source2deploy.buildservice.application.service.RegistryApplicationService;
import com.source2deploy.buildservice.domain.repository.ContainerImageRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RegistryBeanConfig {

    @Bean
    public RegistryApplicationService registryApplicationService(
            ContainerImageRepository repository,
            RegistryEventPublisherPort publisher) {
        return new RegistryApplicationService(repository, publisher);
    }
}
