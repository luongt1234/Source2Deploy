package com.source2deploy.deploymentservice.infrastructure.configuration;

import com.source2deploy.deploymentservice.application.port.output.DeploymentEventPublisherPort;
import com.source2deploy.deploymentservice.application.port.output.DeploymentInboxPort;
import com.source2deploy.deploymentservice.application.port.output.DeploymentOutboxPort;
import com.source2deploy.deploymentservice.application.port.output.EnvironmentVariablesPort;
import com.source2deploy.deploymentservice.application.port.output.IdempotencyPort;
import com.source2deploy.deploymentservice.application.port.output.ProjectConcurrencyGuardPort;
import com.source2deploy.common.persistence.TransactionPort;
import com.source2deploy.deploymentservice.application.service.DeploymentApplicationService;
import com.source2deploy.deploymentservice.application.service.DeploymentWorkflowService;
import com.source2deploy.deploymentservice.domain.repository.DeploymentRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.Duration;

@Configuration
public class DeploymentBeanConfig {

    @Bean
    public Clock deploymentClock() {
        return Clock.systemUTC();
    }

    @Bean
    public DeploymentApplicationService deploymentApplicationService(
            DeploymentRepository deploymentRepository,
            DeploymentEventPublisherPort eventPublisherPort,
            DeploymentOutboxPort outboxPort,
            TransactionPort transactionPort,
            IdempotencyPort idempotencyPort,
            EnvironmentVariablesPort environmentVariablesPort,
            ProjectConcurrencyGuardPort concurrencyGuard,
            Clock deploymentClock,
            @Value("${deployment.timeout.stage-minutes:15}") long stageTimeoutMinutes) {
        return new DeploymentApplicationService(
                deploymentRepository,
                eventPublisherPort,
                outboxPort,
                transactionPort,
                idempotencyPort,
                environmentVariablesPort,
                concurrencyGuard,
                deploymentClock,
                Duration.ofMinutes(stageTimeoutMinutes)
        );
    }

    @Bean
    public DeploymentWorkflowService deploymentWorkflowService(
            DeploymentRepository deploymentRepository,
            DeploymentInboxPort inboxPort,
            DeploymentOutboxPort outboxPort,
            DeploymentEventPublisherPort eventPublisherPort,
            EnvironmentVariablesPort environmentVariablesPort,
            TransactionPort transactionPort,
            Clock deploymentClock,
            @Value("${deployment.timeout.stage-minutes:15}") long stageTimeoutMinutes) {
        return new DeploymentWorkflowService(
                deploymentRepository,
                inboxPort,
                outboxPort,
                eventPublisherPort,
                environmentVariablesPort,
                transactionPort,
                deploymentClock,
                Duration.ofMinutes(stageTimeoutMinutes)
        );
    }
}
