package com.source2deploy.infrastructureservice.application.service;

import com.source2deploy.infrastructureservice.application.port.output.InfrastructureEventPublisherPort;
import com.source2deploy.infrastructureservice.domain.model.InfrastructureDeployment;
import com.source2deploy.infrastructureservice.domain.repository.InfrastructureDeploymentRepository;

import java.util.UUID;

public class InfrastructureApplicationService {

    private final InfrastructureDeploymentRepository repository;
    private final InfrastructureEventPublisherPort publisher;

    public InfrastructureApplicationService(InfrastructureDeploymentRepository repository,
                                            InfrastructureEventPublisherPort publisher) {
        this.repository = repository;
        this.publisher = publisher;
    }

    public InfrastructureDeployment provision(UUID deploymentId, UUID projectId, String env, int containerPort) {
        return provision(UUID.randomUUID(), deploymentId, null, projectId, env, containerPort);
    }

    public InfrastructureDeployment provision(UUID commandId,
                                              UUID deploymentId,
                                              UUID stageExecutionId,
                                              UUID projectId,
                                              String env,
                                              int containerPort) {
        UUID stableId = commandId != null ? commandId : UUID.randomUUID();
        String safeEnv = (env == null || env.isBlank()) ? "production" : env.trim();
        InfrastructureDeployment saved = repository.findById(stableId).orElseGet(() -> {
            InfrastructureDeployment infra = InfrastructureDeployment.createWithId(
                    stableId, deploymentId, projectId, safeEnv);
            String clusterArn = "arn:aws:ecs:us-east-1:123456789012:cluster/source2deploy-" + safeEnv;
            String tgArn = "arn:aws:elasticloadbalancing:us-east-1:123456789012:targetgroup/tg-"
                    + deploymentId.toString().substring(0, 8);
            String albDns = "app-" + safeEnv + "-" + deploymentId.toString().substring(0, 8) + ".source2deploy.com";
            infra.ready(clusterArn, tgArn, albDns);
            return repository.save(infra);
        });

        publisher.publishInfrastructureReady(saved, stageExecutionId);
        return saved;
    }

    public InfrastructureDeployment getById(UUID id) {
        return repository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Infrastructure deployment not found: " + id));
    }
}
