package com.source2deploy.deploymentservice.domain.model;

import com.source2deploy.event.manifest.GroupRolloutEvent;
import com.source2deploy.event.runtime.GroupRuntimeAlert;
import com.source2deploy.event.runtime.GroupRuntimeSample;
import com.source2deploy.event.runtime.GroupRuntimeSample.Counts;
import com.source2deploy.event.runtime.GroupRuntimeSample.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public record RuntimeReport(UUID releaseGroupId, List<Frame> samples, List<Change> digestHistory,
                            List<GroupRuntimeAlert> alerts) {
    public record Change(UUID releaseGroupId, Instant at, GroupRolloutEvent.Phase phase,
                         Map<String,String> images, Map<String,String> previousImages) {}

    public record Frame(Instant from, Instant until, Map<String,Service> services, Double cpuPercent,
                        Long memoryBytes, Long restartCount, Counts ingress, Counts probes, boolean partial) {
        public static Frame from(GroupRuntimeSample sample, String key) {
            var selected = key==null ? sample.services() : Map.of(key,sample.services().get(key));
            int cpuReadings=0, memoryReadings=0, restartReadings=0;
            double cpu=0;
            long memory=0, restarts=0;
            Counts ingress=null, probes=null;
            boolean partial=false;
            for (var service : selected.values()) {
                if (service.cpuPercent()!=null) { cpu+=service.cpuPercent(); cpuReadings++; }
                if (service.memoryBytes()!=null) { memory+=service.memoryBytes(); memoryReadings++; }
                if (service.restartCount()!=null) { restarts+=service.restartCount(); restartReadings++; }
                if (service.ingress()!=null)
                    ingress=ingress==null ? service.ingress() : ingress.plus(service.ingress());
                if (service.probes()!=null)
                    probes=probes==null ? service.probes() : probes.plus(service.probes());
                partial |= service.partial();
            }
            return new Frame(sample.from(),sample.until(),selected,cpuReadings==0 ? null : cpu,
                    memoryReadings==0 ? null : memory,restartReadings==0 ? null : restarts,ingress,probes,partial);
        }
    }
}
