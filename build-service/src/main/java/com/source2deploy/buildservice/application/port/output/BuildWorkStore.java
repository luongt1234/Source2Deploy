package com.source2deploy.buildservice.application.port.output;

import com.source2deploy.event.build.BuildCancelRequestedEvent;
import com.source2deploy.event.build.BuildRequestedEvent;

import java.time.Instant;
import java.util.UUID;

public interface BuildWorkStore {
    record Claim(
            BuildRequestedEvent request,
            UUID token,
            int attempt,
            Instant started,
            Instant deadline,
            BuildRunner.Intent intent) {
        public UUID id() {
            return request.buildJobId();
        }
    }

    record Details(String errorCode, String mode, int attempt, String owner) {}

    Details details(UUID jobId);

    void accept(UUID eventId, BuildRequestedEvent request, String mode);

    void cancel(BuildCancelRequestedEvent request);

    void reject(UUID eventId, UUID jobId, String reason);

    Claim claim(String mode);

    boolean renew(Claim claim);

    void log(Claim claim, String step);

    void beforePush(Claim claim, BuildRunner.Intent intent);

    void finish(Claim claim, BuildRunner.Image image, String error, boolean retry);
}
