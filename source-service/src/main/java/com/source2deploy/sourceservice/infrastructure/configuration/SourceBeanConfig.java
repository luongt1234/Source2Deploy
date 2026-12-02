package com.source2deploy.sourceservice.infrastructure.configuration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.sourceservice.application.port.input.FetchSourceUseCase;
import com.source2deploy.sourceservice.application.port.output.ArtifactStoragePort;
import com.source2deploy.sourceservice.application.port.output.GitCredentialPort;
import com.source2deploy.sourceservice.application.port.output.GitFetchPort;
import com.source2deploy.sourceservice.application.port.output.SourceEventPublisherPort;
import com.source2deploy.sourceservice.application.port.output.TransactionPort;
import com.source2deploy.sourceservice.application.service.GitHubWebhookService;
import com.source2deploy.sourceservice.application.service.SourceApplicationService;
import com.source2deploy.sourceservice.application.service.SourceRepoApplicationService;
import com.source2deploy.sourceservice.domain.repository.SourceRepoRepository;
import com.source2deploy.sourceservice.domain.repository.SourceRepository;
import com.source2deploy.sourceservice.domain.repository.SourceWebhookDeliveryRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

@Configuration
public class SourceBeanConfig {

    @Bean
    public Executor sourceFetchExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Bean
    public SourceApplicationService sourceApplicationService(
            SourceRepository sourceRepository,
            SourceRepoRepository sourceRepoRepository,
            SourceEventPublisherPort eventPublisherPort,
            GitFetchPort gitFetchPort,
            GitCredentialPort gitCredentialPort,
            ArtifactStoragePort artifactStoragePort,
            TransactionPort transactionPort,
            Executor sourceFetchExecutor,
            @Value("${source.artifact.ttl-hours:24}") long ttlHours) {
        return new SourceApplicationService(
                sourceRepository,
                sourceRepoRepository,
                eventPublisherPort,
                gitFetchPort,
                gitCredentialPort,
                artifactStoragePort,
                transactionPort,
                sourceFetchExecutor,
                Duration.ofHours(ttlHours)
        );
    }

    @Bean
    public SourceRepoApplicationService sourceRepoApplicationService(SourceRepoRepository sourceRepoRepository) {
        return new SourceRepoApplicationService(sourceRepoRepository);
    }

    @Bean
    public GitHubWebhookService gitHubWebhookService(
            SourceWebhookDeliveryRepository deliveryRepository,
            SourceRepoRepository sourceRepoRepository,
            FetchSourceUseCase fetchSourceUseCase,
            ObjectMapper objectMapper,
            @Value("${source.webhook.secret:}") String webhookSecret) {
        return new GitHubWebhookService(
                deliveryRepository,
                sourceRepoRepository,
                fetchSourceUseCase,
                objectMapper,
                webhookSecret
        );
    }
}
