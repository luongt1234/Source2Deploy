package com.source2deploy.deployservice.infrastructure.messaging.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.deployservice.application.service.DeployApplicationService;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import com.source2deploy.event.deploy.ApplicationDeployRequestedEvent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
public class InfrastructureReadyConsumer {

    private static final Logger log = LoggerFactory.getLogger(InfrastructureReadyConsumer.class);
    private final DeployApplicationService service;
    private final ObjectMapper mapper;

    public InfrastructureReadyConsumer(DeployApplicationService service, ObjectMapper mapper) {
        this.service = service;
        this.mapper = mapper;
    }

    @org.springframework.beans.factory.annotation.Value("${BUILD_REGISTRY:}")
    private String registry = "";

    @KafkaListener(topics = KafkaTopics.DEPLOY_EVENTS, groupId = "deploy-service-group")
    public void handleApplicationDeployRequested(DomainEvent<?> event) {
        if ("ApplicationDeployRequestedEvent".equals(event.eventType())
                && event.payload() != null) {
            ApplicationDeployRequestedEvent payload =
                    mapper.convertValue(event.payload(), ApplicationDeployRequestedEvent.class);
            log.info(
                    "Received ApplicationDeployRequestedEvent deployment={} image={} env={}"
                            + " commandId={}",
                    payload.deploymentId(),
                    payload.imageUrl(),
                    payload.environment(),
                    payload.commandId());
            var image = payload.imageUrl();
            var digest = payload.imageDigest();
            boolean pinned =
                    image != null
                            && digest != null
                            && digest.matches("sha256:[a-f0-9]{64}")
                            && image.endsWith("@" + digest);
            if ((image != null && image.contains("@") && !pinned)
                    || (digest != null && digest.matches("sha256:[a-f0-9]{64}") && !pinned)
                    || (!registry.isBlank()
                            && (!pinned
                                    || !image.startsWith(
                                            java.net.URI.create(registry).getAuthority() + "/")))) {
                service.rejectImage(
                        payload.commandId(),
                        payload.deploymentId(),
                        payload.stageExecutionId(),
                        payload.projectId(),
                        payload.environment(),
                        payload.ecsClusterArn(),
                        payload.targetGroupArn());
                return;
            }
            service.deploy(
                    payload.commandId(),
                    payload.deploymentId(),
                    payload.stageExecutionId(),
                    payload.projectId(),
                    payload.environment(),
                    payload.imageUrl(),
                    payload.ecsClusterArn(),
                    payload.targetGroupArn(),
                    payload.albDnsName());
        }
    }
}
