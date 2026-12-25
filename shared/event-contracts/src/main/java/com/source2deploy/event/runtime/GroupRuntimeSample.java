package com.source2deploy.event.runtime;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.source2deploy.event.manifest.ServiceDefinition;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** One half-open interval per command. No application text, headers, URLs, IPs or Docker inspect output. */
public record GroupRuntimeSample(UUID commandId, UUID releaseGroupId, UUID projectId, String environment,
                                 long manifestVersion, Instant from, Instant until, Map<String, Service> services) {
    public enum State { CREATED, RUNNING, RESTARTING, PAUSED, EXITED, DEAD, UNAVAILABLE }
    public enum Health { HEALTHY, STARTING, UNHEALTHY, NONE, UNKNOWN }
    public enum Level { ERROR, WARN, INFO, DEBUG, UNKNOWN }
    public enum Kind { HTTP, STARTUP, SHUTDOWN, EXCEPTION, APPLICATION }

    public record Log(Instant at, Level level, Kind kind, Integer httpStatus) {
        public Log {
            Objects.requireNonNull(at);
            Objects.requireNonNull(level);
            Objects.requireNonNull(kind);
            if (httpStatus!=null && (httpStatus<100 || httpStatus>599 || kind!=Kind.HTTP))
                throw new IllegalArgumentException("Invalid log status");
        }
    }

    public record Counts(long requests, long errors, long totalLatencyMs) {
        public Counts {
            if (requests<0 || errors<0 || errors>requests || totalLatencyMs<0 || requests==0 && totalLatencyMs!=0)
                throw new IllegalArgumentException("Invalid measurements");
        }

        @JsonProperty(access = JsonProperty.Access.READ_ONLY)
        public Double averageLatencyMs() { return requests==0 ? null : (double)totalLatencyMs/requests; }
        @JsonProperty(access = JsonProperty.Access.READ_ONLY)
        public Double errorRate() { return requests==0 ? null : (double)errors/requests; }

        public Counts plus(Counts other) {
            return new Counts(Math.addExact(requests,other.requests),Math.addExact(errors,other.errors),
                    Math.addExact(totalLatencyMs,other.totalLatencyMs));
        }
    }

    public record Service(String image, State state, Health health, Double cpuPercent, Long memoryBytes,
                          Integer restartCount, Counts ingress, Counts probes, List<Log> logs, boolean partial) {
        public Service {
            ServiceDefinition.validateImageReference(image);
            Objects.requireNonNull(state);
            Objects.requireNonNull(health);
            logs = List.copyOf(logs);
            if (logs.size()>50 || cpuPercent!=null && (!Double.isFinite(cpuPercent) || cpuPercent<0)
                    || memoryBytes!=null && memoryBytes<0 || restartCount!=null && restartCount<0)
                throw new IllegalArgumentException("Invalid runtime sample");
        }
    }

    public GroupRuntimeSample {
        Objects.requireNonNull(commandId);
        Objects.requireNonNull(releaseGroupId);
        Objects.requireNonNull(projectId);
        services = Map.copyOf(services);
        if (services.isEmpty() || services.size()>20 || environment==null || !environment.matches("[A-Za-z0-9._-]{1,50}")
                || manifestVersion<1 || !from.isBefore(until))
            throw new IllegalArgumentException("Invalid sample scope");
        services.forEach((key,service) -> {
            ServiceDefinition.validateKey(key);
            if (service.logs().stream().anyMatch(log -> log.at().isBefore(from) || !log.at().isBefore(until)))
                throw new IllegalArgumentException("Log outside interval");
        });
    }
}
