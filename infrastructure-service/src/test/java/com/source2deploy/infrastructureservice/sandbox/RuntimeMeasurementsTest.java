package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.event.runtime.GroupRuntimeSample;
import com.source2deploy.event.runtime.GroupRuntimeSample.*;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RuntimeMeasurementsTest {
    final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    final Instant at = Instant.parse("2026-12-24T04:00:00Z");
    final RuntimeMeasurements window = new RuntimeMeasurements(at,at.plusSeconds(10));

    @Test void parsesStatsAndKeepsMissingDistinctFromIdle() throws Exception {
        var stats = json.createObjectNode().put("CPUPerc","137.53%").put("MemUsage","12.5MiB / 128MiB");
        assertEquals(new RuntimeMeasurements.Usage(137.53,13107200),RuntimeMeasurements.usage(stats));
        assertEquals(0,RuntimeMeasurements.usage(stats.put("MemUsage","0B / 128MiB")).bytes());
        assertNull(RuntimeMeasurements.usage(stats.put("CPUPerc","--")));
        assertNull(RuntimeMeasurements.usage(stats.put("CPUPerc","99%").put("MemUsage","n/a")));
        assertNull(new Counts(0,0,0).errorRate());
        assertThrows(IllegalArgumentException.class,() -> new Counts(1,2,3));
    }

    @Test void countsOnlyServingIpAndIntervalAndSeparatesHealthFromIngress() throws Exception {
        var traffic = window.traffic("""
                2026-12-24T04:00:00Z s2d-http app_api 10.0.0.2 200 10
                2026-12-24T04:00:01Z s2d-http app_api 10.0.0.3 200 999
                2026-12-24T04:00:01Z s2d-http app_other 10.0.0.2 200 999
                2026-12-24T04:00:01Z s2d-http app_api 10.0.0.2 503 16
                2026-12-24T04:00:10Z s2d-http app_api 10.0.0.2 500 100
                ""","api","10.0.0.2");
        assertEquals(new Counts(2,1,26),traffic.counts());
        assertEquals(13.0,traffic.counts().averageLatencyMs());
        assertEquals(0.5,traffic.counts().errorRate());
        var health = json.createArrayNode();
        health.addObject().put("Start",at.toString()).put("End",at.plusMillis(3).toString())
                .put("ExitCode",1).put("Output","private");
        assertEquals(new Counts(1,1,3),window.probes(health));
    }

    @Test void neverForwardsRawLogContentAndBoundsPayload() throws Exception {
        var logs = window.logs(at+" ERROR SQLException secret=fixture\n"
                +at+" \"GET /?token=fixture HTTP/1.1\" 502 8");
        assertEquals(Kind.EXCEPTION,logs.lines().getFirst().kind());
        assertEquals(502,logs.lines().getLast().httpStatus());
        var limit = window.logs((at+" INFO fixture\n").repeat(51));
        assertTrue(limit.partial());
        assertEquals(50,limit.lines().size());
        var sample = new GroupRuntimeSample(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),"test",1,
                at,at.plusSeconds(10),Map.of("api",new Service("local/api@sha256:"+"a".repeat(64),
                State.RUNNING,Health.HEALTHY,1.0,1024L,0,new Counts(1,1,7),null,logs.lines(),false)));
        String wire = json.writeValueAsString(sample);
        assertFalse(wire.contains("fixture"));
        assertFalse(wire.contains("SQLException"));
        assertTrue(wire.contains("averageLatencyMs"));
        assertEquals(sample,json.readValue(wire,GroupRuntimeSample.class));
    }
}
