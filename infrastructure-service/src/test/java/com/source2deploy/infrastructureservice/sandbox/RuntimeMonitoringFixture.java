package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.GroupRolloutEvent;
import com.source2deploy.event.runtime.GroupRuntimeAlert;
import com.source2deploy.event.runtime.GroupRuntimeSample;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.Duration;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

record RuntimeMonitoringFixture(ObjectMapper json, KafkaTemplate<String,Object> kafka, String broker) {
    void verify(GroupInfrastructureRequestedEvent request) throws Exception {
        var failedGroup = UUID.randomUUID();
        var decision = new GroupRolloutEvent(UUID.randomUUID(),failedGroup,request.projectId(),"test",1,3,
                GroupRolloutEvent.Phase.ROLLBACK_FAILED,List.of(),null,Map.of(),GroupRolloutEvent.Failure.TIMEOUT);
        for (int i=0;i<2;i++)
            kafka.send(KafkaTopics.GROUP_ROLLOUT_EVENTS,failedGroup.toString(),
                    DomainEvent.of("GroupRolloutEvent",failedGroup,failedGroup,decision)).get();

        var alerts = EnumSet.noneOf(GroupRuntimeAlert.Reason.class);
        boolean usage = false, health = false, logs = false;
        long requests = 0, failures = 0;
        try (var consumer = new KafkaConsumer<>(Map.of("bootstrap.servers",broker,"group.id","runtime-test",
                "auto.offset.reset","earliest"),new StringDeserializer(),new StringDeserializer())) {
            consumer.subscribe(List.of(KafkaTopics.GROUP_RUNTIME_SAMPLES,KafkaTopics.GROUP_RUNTIME_ALERTS));
            for (int i=0;i<60;i++) {
                for (var record : consumer.poll(Duration.ofSeconds(1))) {
                    assertFalse(record.value().contains("must-not-leak"));
                    assertFalse(record.value().contains("s2d-secret://"));
                    var payload = json.readTree(record.value()).path("payload");
                    if (record.topic().equals(KafkaTopics.GROUP_RUNTIME_ALERTS)) {
                        var alert = json.treeToValue(payload,GroupRuntimeAlert.class);
                        assertEquals(failedGroup,alert.releaseGroupId());
                        assertTrue(alerts.add(alert.reason()));
                        continue;
                    }
                    var sample = json.treeToValue(payload,GroupRuntimeSample.class);
                    assertEquals(request.commandId(),sample.commandId());
                    assertEquals(request.releaseGroupId().toString(),record.key());
                    var api = sample.services().get("api");
                    var worker = sample.services().get("worker");
                    assertNull(worker.ingress());
                    usage |= api.cpuPercent()!=null && api.memoryBytes()!=null && api.memoryBytes()>0
                            && Integer.valueOf(0).equals(api.restartCount());
                    health |= worker.probes()!=null && worker.probes().requests()>0;
                    logs |= api.logs().stream().anyMatch(log -> Integer.valueOf(503).equals(log.httpStatus()));
                    if (api.ingress()!=null && api.ingress().requests()>0) {
                        assertNotNull(api.ingress().averageLatencyMs());
                        requests += api.ingress().requests();
                        failures += api.ingress().errors();
                    }
                }
                if (usage && health && logs && requests>=2 && failures>=1 && alerts.size()==2) return;
            }
        }
        fail("usage="+usage+", health="+health+", logs="+logs+", requests="+requests+", 5xx="+failures+", alerts="+alerts);
    }
}
