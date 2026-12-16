package com.source2deploy.sourceservice.presentation.controller;

import com.source2deploy.common.i18n.MessageResolverHolder;
import com.source2deploy.common.web.filter.CorrelationIdContext;
import com.source2deploy.common.web.response.ApiResponse;
import com.source2deploy.sourceservice.application.port.input.HandleGitHubWebhookUseCase;
import com.source2deploy.sourceservice.domain.exception.SourceMessageCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;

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
                    .body(failedWithData(SourceMessageCode.WEBHOOK_UNAUTHORIZED, result));
        }
        if ("FAILED".equals(result.status())) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(failedWithData(SourceMessageCode.WEBHOOK_FAILED, result));
        }
        if (result.duplicate()) {
            return ResponseEntity.ok(ApiResponse.ok(result, SourceMessageCode.WEBHOOK_DUPLICATE));
        }
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(ApiResponse.ok(result, SourceMessageCode.WEBHOOK_ACCEPTED));
    }

    private ApiResponse<HandleGitHubWebhookUseCase.WebhookHandleResult> failedWithData(
            SourceMessageCode code,
            HandleGitHubWebhookUseCase.WebhookHandleResult data) {
        return new ApiResponse<>(
                false,
                code.code(),
                MessageResolverHolder.resolve(code),
                data,
                CorrelationIdContext.current(),
                Instant.now()
        );
    }
}
