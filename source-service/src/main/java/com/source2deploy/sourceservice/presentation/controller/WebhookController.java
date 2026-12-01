package com.source2deploy.sourceservice.presentation.controller;

import com.source2deploy.sourceservice.application.port.input.HandleGitHubWebhookUseCase;
import com.source2deploy.sourceservice.presentation.response.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/sources/webhooks")
@Tag(name = "Source Webhooks", description = "Git provider webhook endpoints for auto-sync")
public class WebhookController {

    private final HandleGitHubWebhookUseCase handleGitHubWebhookUseCase;

    public WebhookController(HandleGitHubWebhookUseCase handleGitHubWebhookUseCase) {
        this.handleGitHubWebhookUseCase = handleGitHubWebhookUseCase;
    }

    @PostMapping("/github")
    @Operation(summary = "Receive GitHub push webhook",
            description = "Verifies HMAC signature, enforces idempotency via X-GitHub-Delivery, and triggers async fetch")
    public ResponseEntity<ApiResponse<HandleGitHubWebhookUseCase.WebhookHandleResult>> handleGitHubWebhook(
            @RequestHeader(value = "X-GitHub-Delivery", required = false) String deliveryId,
            @RequestHeader(value = "X-GitHub-Event", required = false) String eventType,
            @RequestHeader(value = "X-Hub-Signature-256", required = false) String signature256,
            @RequestBody(required = false) String rawPayload) {

        HandleGitHubWebhookUseCase.WebhookHandleResult result = handleGitHubWebhookUseCase
                .handleGitHubWebhook(deliveryId, eventType, signature256, rawPayload);

        if ("UNAUTHORIZED".equals(result.status())) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new ApiResponse<>(false, result.message(), result, java.time.Instant.now()));
        }
        if ("FAILED".equals(result.status())) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(new ApiResponse<>(false, result.message(), result, java.time.Instant.now()));
        }
        if (result.duplicate()) {
            return ResponseEntity.ok(ApiResponse.ok(result, result.message()));
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.ok(result, result.message()));
    }
}
