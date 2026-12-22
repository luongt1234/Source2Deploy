package com.source2deploy.event.build;

import java.util.UUID;

public record BuildCancelRequestedEvent(
        UUID buildJobId, UUID deploymentId, UUID stageExecutionId) {}
