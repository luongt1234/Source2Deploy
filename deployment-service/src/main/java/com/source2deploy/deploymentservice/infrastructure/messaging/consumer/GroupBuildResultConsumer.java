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

@Component
public class GroupBuildResultConsumer {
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
        if ("BuildCompletedEvent".equals(event.eventType())) {
            var p = mapper.convertValue(event.payload(), BuildCompletedEvent.class);
            if (p.group() == null) return;
            boolean verified = registry != null && p.imageRepository() != null && p.imageRepository().length() <= 255
                    && p.imageRepository().equals(registry + "/" + p.group().repository(prefix, p.projectId()))
                    && p.imageDigest() != null && p.imageDigest().matches("sha256:[0-9a-f]{64}");
            result = new Result(p.group(), p.projectId(), p.deploymentId(), p.stageExecutionId(), p.buildJobId(),
                    p.imageRepository(), p.imageTag(), p.imageDigest(), verified ? null : "INVALID_IMAGE_RESULT");
        } else if ("BuildFailedEvent".equals(event.eventType())) {
            var p = mapper.convertValue(event.payload(), BuildFailedEvent.class);
            if (p.group() == null) return;
            var error = p.errorCode() != null && p.errorCode().matches("[A-Z0-9_]{1,80}") ? p.errorCode() : "BUILD_FAILED";
            result = new Result(p.group(), p.projectId(), p.deploymentId(), p.stageExecutionId(), p.buildJobId(),
                    null, null, null, error);
        } else return;
        if (!result.ref().releaseGroupId().equals(event.correlationId())
                || !result.deployment().equals(event.aggregateId())) return;
        builds.finish(result, clock.instant());
    }
}
