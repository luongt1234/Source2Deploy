package com.source2deploy.deploymentservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.deploymentservice.infrastructure.persistence.ReleaseBuildStore;
import com.source2deploy.deploymentservice.infrastructure.persistence.ReleaseBuildStore.Result;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.build.BuildCompletedEvent;
import com.source2deploy.event.build.BuildFailedEvent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;
import java.time.Clock;
import java.util.Set;

@Component
public class GroupBuildResultConsumer {
    private static final Set<String> SAFE_ERRORS = Set.of("BUILD_CANCELLED", "BUILD_TIMEOUT",
            "DOCKER_BUILD_FAILED", "BUILD_IO_ERROR", "INVALID_IMAGE_INPUT", "REGISTRY_PUSH_FAILED",
            "REGISTRY_ACCESS_DENIED", "IMAGE_SCAN_STALE", "IMAGE_SCAN_FAILED", "IMAGE_POLICY_REJECTED",
            "SNAPSHOT_EXPIRED", "CHECKSUM_MISMATCH");
    private final ReleaseBuildStore builds;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final String registry;
    private final String prefix;

    public GroupBuildResultConsumer(ReleaseBuildStore builds, ObjectMapper mapper, Clock clock,
                                    @Value("${BUILD_REGISTRY:}") String endpoint,
                                    @Value("${BUILD_REPOSITORY_PREFIX:source2deploy}") String prefix) {
        this.builds = builds;
        this.mapper = mapper;
        this.clock = clock;
        this.registry = URI.create(endpoint).getAuthority();
        this.prefix = prefix;
    }

    @Transactional
    @KafkaListener(topics = KafkaTopics.GROUP_BUILD_EVENTS, groupId = "deployment-group-builds")
    public void receive(DomainEvent<?> event) {
        if (event == null || event.eventId() == null || event.version() != 1 || event.payload() == null) return;
        Result result;
        try {
            result = decode(event);
        } catch (IllegalArgumentException invalid) {
            // Mapper errors can include values from untrusted worker output.
            return;
        }
        if (result == null || !result.ref().releaseGroupId().equals(event.correlationId())
                || !result.deployment().equals(event.aggregateId())) return;
        builds.accept(event.eventId(), event.eventType(), result, clock.instant());
    }

    private Result decode(DomainEvent<?> event) {
        if ("BuildCompletedEvent".equals(event.eventType())) {
            var p = mapper.convertValue(event.payload(), BuildCompletedEvent.class);
            if (p == null || p.group() == null) return null;
            boolean verified = registry != null && p.imageRepository() != null && p.imageRepository().length() <= 255
                    && p.imageRepository().equals(registry + "/" + p.group().repository(prefix, p.projectId()))
                    && p.imageDigest() != null && p.imageDigest().matches("sha256:[0-9a-f]{64}");
            return new Result(p.group(), p.projectId(), p.deploymentId(), p.stageExecutionId(), p.buildJobId(),
                    p.imageRepository(), p.imageTag(), p.imageDigest(), verified ? null : "INVALID_IMAGE_RESULT");
        } else if ("BuildFailedEvent".equals(event.eventType())) {
            var p = mapper.convertValue(event.payload(), BuildFailedEvent.class);
            if (p == null || p.group() == null) return null;
            var error = p.errorCode() != null && SAFE_ERRORS.contains(p.errorCode()) ? p.errorCode() : "BUILD_FAILED";
            return new Result(p.group(), p.projectId(), p.deploymentId(), p.stageExecutionId(), p.buildJobId(),
                    null, null, null, error);
        }
        return null;
    }
}
