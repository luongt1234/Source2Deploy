package com.source2deploy.deploymentservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.deploymentservice.infrastructure.persistence.ReleaseRuntimeStore;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.runtime.GroupRuntimeAlert;
import com.source2deploy.event.runtime.GroupRuntimeSample;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class RuntimeConsumer {
    private final ObjectMapper json;
    private final ReleaseRuntimeStore store;

    public RuntimeConsumer(ObjectMapper json, ReleaseRuntimeStore store) {
        this.json = json;
        this.store = store;
    }

    private <T> T payload(DomainEvent<?> event, Class<T> type) {
        if (event==null || event.version()!=1 || !type.getSimpleName().equals(event.eventType())
                || event.eventId()==null || event.occurredAt()==null || event.aggregateId()==null
                || !event.aggregateId().equals(event.correlationId())) return null;
        try {
            return json.convertValue(event.payload(),type);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    @Transactional
    @KafkaListener(topics=KafkaTopics.GROUP_RUNTIME_SAMPLES,groupId="deployment-runtime-samples")
    public void sample(DomainEvent<?> event) throws JsonProcessingException {
        var sample = payload(event,GroupRuntimeSample.class);
        if (sample!=null && event.aggregateId().equals(sample.releaseGroupId()))
            store.sample(event.eventId(),sample);
    }

    @Transactional
    @KafkaListener(topics=KafkaTopics.GROUP_RUNTIME_ALERTS,groupId="deployment-runtime-alerts")
    public void alert(DomainEvent<?> event) throws JsonProcessingException {
        var alert = payload(event,GroupRuntimeAlert.class);
        if (alert!=null && event.aggregateId().equals(alert.releaseGroupId())) store.alert(alert);
    }
}
