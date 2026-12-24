package com.source2deploy.infrastructureservice.sandbox;

import com.source2deploy.event.manifest.GroupInfrastructureRequestedEvent;
import com.source2deploy.event.manifest.GroupInfrastructureResultEvent;

import java.util.Map;

interface SandboxRuntime {
    void preflight(GroupInfrastructureRequestedEvent request, Map<String, SandboxPolicy.Grant> grants);
    GroupInfrastructureResultEvent prepare(GroupInfrastructureRequestedEvent request, Map<String, SandboxPolicy.Grant> grants);
    void retire(GroupInfrastructureRequestedEvent request);
}
