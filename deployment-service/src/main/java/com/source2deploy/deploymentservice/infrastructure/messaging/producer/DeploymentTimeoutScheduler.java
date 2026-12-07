package com.source2deploy.deploymentservice.infrastructure.messaging.producer;

import com.source2deploy.deploymentservice.application.port.input.DeploymentWorkflowUseCase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class DeploymentTimeoutScheduler {

    private static final Logger log = LoggerFactory.getLogger(DeploymentTimeoutScheduler.class);
    private final DeploymentWorkflowUseCase workflowUseCase;

    public DeploymentTimeoutScheduler(DeploymentWorkflowUseCase workflowUseCase) {
        this.workflowUseCase = workflowUseCase;
    }

    @Scheduled(fixedDelayString = "${deployment.timeout.poll-interval-ms:30000}")
    public void reconcileTimedOutStages() {
        int count = workflowUseCase.reconcileExpiredStages();
        if (count > 0) {
            log.warn("Reconciled {} timed-out deployment stage(s)", count);
        }
    }
}
