package com.source2deploy.sourceservice.application.port.input;

public interface HandleGitHubWebhookUseCase {

    WebhookHandleResult handleGitHubWebhook(
            String deliveryId,
            String eventType,
            String signature256,
            String rawPayload
    );

    record WebhookHandleResult(
            boolean accepted,
            boolean duplicate,
            boolean signatureValid,
            String status,
            String message
    ) {}
}
