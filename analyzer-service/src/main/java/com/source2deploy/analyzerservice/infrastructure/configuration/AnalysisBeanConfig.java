package com.source2deploy.analyzerservice.infrastructure.configuration;

import com.source2deploy.analyzerservice.application.port.output.AnalysisEventPublisherPort;
import com.source2deploy.analyzerservice.application.port.output.SourceArtifactReaderPort;
import com.source2deploy.analyzerservice.application.service.AnalysisApplicationService;
import com.source2deploy.analyzerservice.domain.detector.ProjectAnalysisEngine;
import com.source2deploy.analyzerservice.domain.repository.AnalysisJobRepository;
import com.source2deploy.analyzerservice.infrastructure.storage.CompositeSourceArtifactReader;
import com.source2deploy.analyzerservice.infrastructure.storage.LocalSourceArtifactReader;
import com.source2deploy.analyzerservice.infrastructure.storage.S3SourceArtifactReader;
import com.source2deploy.analyzerservice.infrastructure.storage.TarGzSafeExtractor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3ClientBuilder;
import software.amazon.awssdk.services.s3.S3Configuration;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

@Configuration
public class AnalysisBeanConfig {

    @Bean
    public TarGzSafeExtractor tarGzSafeExtractor(
            @Value("${analyzer.storage.max-entries:10000}") int maxEntries,
            @Value("${analyzer.storage.max-file-bytes:20971520}") long maxFileBytes,
            @Value("${analyzer.storage.max-total-bytes:209715200}") long maxTotalBytes) {
        return new TarGzSafeExtractor(maxEntries, maxFileBytes, maxTotalBytes);
    }

    @Bean
    public S3Client analyzerS3Client(
            @Value("${analyzer.storage.s3.endpoint:}") String endpoint,
            @Value("${analyzer.storage.s3.region:us-east-1}") String region,
            @Value("${analyzer.storage.s3.access-key:}") String accessKey,
            @Value("${analyzer.storage.s3.secret-key:}") String secretKey,
            @Value("${analyzer.storage.s3.path-style-access:true}") boolean pathStyleAccess) {
        S3ClientBuilder builder = S3Client.builder()
                .region(Region.of(region))
                .serviceConfiguration(S3Configuration.builder()
                        .pathStyleAccessEnabled(pathStyleAccess)
                        .build());

        if (endpoint != null && !endpoint.isBlank()) {
            builder.endpointOverride(URI.create(endpoint.trim()));
        }
        if (accessKey != null && !accessKey.isBlank() && secretKey != null && !secretKey.isBlank()) {
            builder.credentialsProvider(StaticCredentialsProvider.create(
                    AwsBasicCredentials.create(accessKey.trim(), secretKey.trim())));
        } else {
            builder.credentialsProvider(DefaultCredentialsProvider.create());
        }
        return builder.build();
    }

    @Bean
    public SourceArtifactReaderPort sourceArtifactReaderPort(
            TarGzSafeExtractor extractor,
            S3Client analyzerS3Client,
            @Value("${analyzer.storage.local-root:}") String localRoot,
            @Value("${analyzer.storage.s3.bucket:}") String allowedBucket,
            @Value("${analyzer.storage.s3.prefix:}") String allowedPrefix) {
        Path rootPath = (localRoot != null && !localRoot.isBlank()) ? Path.of(localRoot.trim()) : null;
        LocalSourceArtifactReader localReader = new LocalSourceArtifactReader(rootPath, extractor);
        S3SourceArtifactReader s3Reader = new S3SourceArtifactReader(analyzerS3Client, allowedBucket, allowedPrefix, extractor);
        return new CompositeSourceArtifactReader(localReader, s3Reader);
    }

    @Bean
    public ProjectAnalysisEngine projectAnalysisEngine() {
        return new ProjectAnalysisEngine();
    }

    @Bean
    public AnalysisApplicationService analysisApplicationService(
            AnalysisJobRepository repository,
            AnalysisEventPublisherPort publisher,
            SourceArtifactReaderPort artifactReader,
            ProjectAnalysisEngine analysisEngine,
            @Value("${analyzer.worker.id:}") String workerId,
            @Value("${analyzer.worker.lease-seconds:300}") long leaseSeconds,
            @Value("${analyzer.worker.max-storage-retries:2}") int maxStorageRetries) {
        String effectiveWorkerId = (workerId != null && !workerId.isBlank())
                ? workerId.trim()
                : "analyzer-" + UUID.randomUUID();
        return new AnalysisApplicationService(
                repository,
                publisher,
                artifactReader,
                analysisEngine,
                effectiveWorkerId,
                Duration.ofSeconds(leaseSeconds),
                maxStorageRetries,
                Clock.systemUTC()
        );
    }
}
