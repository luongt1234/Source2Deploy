package com.source2deploy.deploymentservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.deploymentservice.infrastructure.persistence.ReleaseStore;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.manifest.GroupRolloutEvent;
import com.source2deploy.event.manifest.GroupRolloutControl;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class GroupRolloutConsumer {
    private final ReleaseStore store;
    private final ObjectMapper json;

    public GroupRolloutConsumer(ReleaseStore store, ObjectMapper json) {
        this.store = store;
        this.json = json;
    }

    @Transactional
    @KafkaListener(topics = KafkaTopics.GROUP_ROLLOUT_EVENTS, groupId = "deployment-rollout-progress")
    public void receive(DomainEvent<?> event) {
        if (event == null || event.version()!=1 || !"GroupRolloutEvent".equals(event.eventType())) return;
        GroupRolloutEvent progress;
        try {
            progress = json.convertValue(event.payload(),GroupRolloutEvent.class);
        } catch (IllegalArgumentException invalid) {
            return;
        }
        if (progress != null && progress.releaseGroupId() != null && progress.releaseGroupId().equals(event.aggregateId())
                && progress.releaseGroupId().equals(event.correlationId())) store.recordRollout(progress,event.occurredAt());
    }

    @Transactional
    @KafkaListener(topics = KafkaTopics.GROUP_ROLLOUT_CONTROL_RESULTS, groupId = "deployment-rollout-controls")
    public void controlResult(DomainEvent<?> event) {
        if (event==null || event.version()!=1 || !"GroupRolloutControlResult".equals(event.eventType())
                || event.eventId()==null || event.aggregateId()==null
                || !event.aggregateId().equals(event.correlationId())) return;
        GroupRolloutControl.Result result;
        try {
            result = json.convertValue(event.payload(),GroupRolloutControl.Result.class);
        } catch (IllegalArgumentException malformed) {
            return;
        }
        if (result!=null && event.aggregateId().equals(result.request().releaseGroupId())) store.controlResult(result);
    }
}
