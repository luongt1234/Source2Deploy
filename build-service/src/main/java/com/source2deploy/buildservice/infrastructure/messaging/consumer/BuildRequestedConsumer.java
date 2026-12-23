package com.source2deploy.buildservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.buildservice.application.port.output.BuildRunner;
import com.source2deploy.buildservice.application.port.output.BuildWorkStore;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.build.BuildCancelRequestedEvent;
import com.source2deploy.event.build.BuildRequestedEvent;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class BuildRequestedConsumer {
    private final BuildWorkStore queue;
    private final BuildRunner runner;
    private final ObjectMapper mapper;

    public BuildRequestedConsumer(BuildWorkStore queue, BuildRunner runner, ObjectMapper mapper) {
        this.queue = queue;
        this.runner = runner;
        this.mapper = mapper;
    }

    @KafkaListener(topics = KafkaTopics.BUILD_EVENTS, groupId = "build-service-group")
    public void handleBuildRequested(DomainEvent<?> event) {
        consume(event, false);
    }

    @KafkaListener(topics = KafkaTopics.GROUP_BUILD_EVENTS, groupId = "build-service-group")
    public void handleGroupCommand(DomainEvent<?> event) {
        consume(event, true);
    }

    private void consume(DomainEvent<?> event, boolean grouped) {
        if (event == null
                || !("BuildRequestedEvent".equals(event.eventType())
                        || "BuildCancelRequestedEvent".equals(event.eventType()))) return;
        if (event.eventId() == null || event.version() != 1) {
            queue.reject(event.eventId(), null, "INVALID_ENVELOPE");
            return;
        }
        try {
            if ("BuildRequestedEvent".equals(event.eventType())) {
                var request = mapper.convertValue(event.payload(), BuildRequestedEvent.class);
                if (request == null) throw new IllegalArgumentException();
                if (grouped != (request.group() != null) || grouped &&
                        (!request.group().releaseGroupId().equals(event.correlationId())
                                || !request.deploymentId().equals(event.aggregateId()))) {
                    queue.reject(event.eventId(), request.buildJobId(), "WRONG_BUILD_TOPIC");
                    return;
                }
                queue.accept(event.eventId(), request, runner.mode());
            } else if ("BuildCancelRequestedEvent".equals(event.eventType())) {
                var cancel = mapper.convertValue(event.payload(), BuildCancelRequestedEvent.class);
                if (cancel == null
                        || cancel.buildJobId() == null
                        || cancel.deploymentId() == null
                        || cancel.stageExecutionId() == null) throw new IllegalArgumentException();
                if (grouped != (cancel.group() != null) || grouped &&
                        (!cancel.group().releaseGroupId().equals(event.correlationId())
                                || !cancel.deploymentId().equals(event.aggregateId()))) {
                    queue.reject(event.eventId(), cancel.buildJobId(), "WRONG_BUILD_TOPIC");
                    return;
                }
                queue.cancel(cancel);
            }
        } catch (IllegalArgumentException | NullPointerException invalid) {
            queue.reject(event.eventId(), null, "MALFORMED_COMMAND");
        }
    }
}
