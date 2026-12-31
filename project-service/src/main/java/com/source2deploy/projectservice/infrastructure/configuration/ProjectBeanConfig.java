package com.source2deploy.projectservice.infrastructure.configuration;

import com.source2deploy.projectservice.application.port.output.ProjectEventPublisherPort;
import com.source2deploy.projectservice.application.service.ProjectApplicationService;
import com.source2deploy.projectservice.application.service.ProjectRepositoryCatalog;
import com.source2deploy.projectservice.domain.repository.ProjectRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Arrays;
import java.util.List;

/**
 * Spring Configuration wiring clean architecture dependencies using constructor injection.
 */
@Configuration
public class ProjectBeanConfig {

    @Bean
    public ProjectApplicationService projectApplicationService(
            ProjectRepository projectRepository,
            ProjectEventPublisherPort eventPublisherPort,
            ProjectRepositoryCatalog repositoryCatalog,
            @Value("${project.default-grant-environments:dev}") String defaultGrantEnvironments) {
        List<String> envs = defaultGrantEnvironments == null || defaultGrantEnvironments.isBlank()
                ? List.of()
                : Arrays.stream(defaultGrantEnvironments.split(","))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .toList();
        return new ProjectApplicationService(projectRepository, eventPublisherPort, repositoryCatalog, envs);
    }
}
