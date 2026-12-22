package com.source2deploy.buildservice.infrastructure.runner;

import com.source2deploy.buildservice.application.port.output.BuildRunner;
import com.source2deploy.event.build.BuildRequestedEvent;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "build.mode", havingValue = "simulated")
public class SimulatedRunner implements BuildRunner {
    public String mode() {
        return "simulated";
    }

    public Image run(BuildRequestedEvent request, Context context) {
        return new Image(
                "source2deploy/" + request.projectId(),
                "job-" + request.buildJobId(),
                "simulated:" + request.buildJobId(),
                0L,
                "Simulation only. No image was pushed.");
    }
}
