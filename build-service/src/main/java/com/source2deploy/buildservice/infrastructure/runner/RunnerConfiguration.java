package com.source2deploy.buildservice.infrastructure.runner;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import software.amazon.awssdk.auth.credentials.*;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.ecr.EcrClient;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;

@Configuration
@ConditionalOnExpression("'${build.mode}' != 'simulated'")
public class RunnerConfiguration {
    @Value("${BUILD_EVIDENCE_DIR:}") private String evidence = "";
    @Value("${BUILD_SIGNING_DIR:}") private String signing = "";
    @Value("${BUILD_TRIVY_CACHE:}") private String cache = "";
    @Value("${BUILD_REGISTRY_CREDENTIALS_DIR:}") private String credentialsDir = "";
    @Value("${BUILD_HARBOR_VERIFY_IMMUTABILITY:true}") private boolean verifyHarborImmutability = true;

    @Bean
    S3Client buildStorage(
            @Value("${STORAGE_S3_ENDPOINT:}") String endpoint,
            @Value("${STORAGE_S3_REGION:us-east-1}") String region,
            @Value("${STORAGE_S3_ACCESS_KEY:}") String key,
            @Value("${STORAGE_S3_SECRET_KEY:}") String secret) {
        var client = S3Client.builder().region(Region.of(region));
        if (!endpoint.isBlank()) client.endpointOverride(URI.create(endpoint)).forcePathStyle(true);
        if (!key.isBlank())
            client.credentialsProvider(
                    StaticCredentialsProvider.create(AwsBasicCredentials.create(key, secret)));
        return client.build();
    }

    @Bean
    ContainerRunner containerRunner(
            S3Client storage,
            ObjectMapper mapper,
            @Value("${build.mode}") String mode,
            @Value("${BUILD_REGISTRY}") URI endpoint,
            @Value("${STORAGE_S3_BUCKET}") String bucket,
            @Value("${BUILD_BUILDER:}") String builder,
            @Value("${BUILD_REPOSITORY_PREFIX:source2deploy}") String prefix,
            @Value("${BUILD_ECR_REGION:us-east-1}") String region) {
        if (!prefix.matches("[a-z0-9][a-z0-9_-]{0,80}")
                || bucket.isBlank()
                || endpoint.getHost() == null
                || endpoint.getUserInfo() != null
                || !endpoint.getPath().isEmpty()
                || endpoint.getQuery() != null
                || endpoint.getFragment() != null)
            throw new IllegalArgumentException("Invalid registry or storage config");
        OciRegistry registry;
        if ("ecr".equals(mode)) {
            if (builder.isBlank()
                    || !endpoint.toString()
                            .matches(
                                    "https://[0-9]{12}\\.dkr\\.ecr\\."
                                            + java.util.regex.Pattern.quote(region)
                                            + "\\.amazonaws\\.com")) {
                throw new IllegalArgumentException(
                        "ECR requires a named builder and a regional ECR HTTPS endpoint");
            }
            registry = new OciRegistry(mapper, endpoint, new EcrToken(region));
        } else if ("harbor".equals(mode)) {
            boolean loopback = java.util.Set.of("localhost", "127.0.0.1", "[::1]").contains(endpoint.getHost());
            if (!"https".equals(endpoint.getScheme()) && !("http".equals(endpoint.getScheme()) && loopback)) {
                throw new IllegalArgumentException("Harbor requires HTTPS outside loopback");
            }
            if (credentialsDir.isBlank() || !java.nio.file.Path.of(credentialsDir).isAbsolute()) {
                throw new IllegalArgumentException("Harbor requires an absolute BUILD_REGISTRY_CREDENTIALS_DIR");
            }
            registry = new OciRegistry(mapper, endpoint, null);
        } else if (("local".equals(mode) || "isolated".equals(mode))
                && ("http".equals(endpoint.getScheme()) || "https".equals(endpoint.getScheme()))) {
            registry = new OciRegistry(mapper, endpoint, null);
        } else throw new IllegalArgumentException("Unknown build mode or registry");
        SignedPublisher publisher = null;
        if (!evidence.isBlank() || !signing.isBlank() || !cache.isBlank()) {
            if (!"isolated".equals(mode) || evidence.isBlank() || signing.isBlank() || cache.isBlank())
                throw new IllegalArgumentException("Signed publication requires isolated builder, keys, cache and evidence");
            publisher = new SignedPublisher(mapper, java.nio.file.Path.of(signing), java.nio.file.Path.of(evidence), cache);
        }
        return new ContainerRunner(
                mode,
                new SnapshotReader(storage, bucket),
                registry,
                builder,
                prefix,
                publisher,
                credentialsDir.isBlank() ? null : java.nio.file.Path.of(credentialsDir).normalize(),
                verifyHarborImmutability,
                endpoint);
    }

    static final class EcrToken implements java.util.function.Supplier<String> {
        private final java.util.function.Supplier<EcrClient> factory;
        private String token;
        private java.time.Instant expires;

        EcrToken(String region) {
            this(() -> EcrClient.builder().region(Region.of(region)).build());
        }

        EcrToken(java.util.function.Supplier<EcrClient> factory) {
            this.factory = factory;
        }

        public synchronized String get() {
            if (token == null || expires.isBefore(java.time.Instant.now().plusSeconds(300))) {
                try (var client = factory.get()) {
                    var auth =
                            client.getAuthorizationToken(
                                            software.amazon.awssdk.services.ecr.model
                                                    .GetAuthorizationTokenRequest.builder()
                                                    .build())
                                    .authorizationData()
                                    .getFirst();
                    token = auth.authorizationToken();
                    expires = auth.expiresAt();
                }
            }
            return token;
        }
    }
}
