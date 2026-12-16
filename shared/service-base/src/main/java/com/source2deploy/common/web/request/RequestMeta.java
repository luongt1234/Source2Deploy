package com.source2deploy.common.web.request;

import java.util.UUID;

/**
 * Metadata kỹ thuật gắn kèm request (correlationId, idempotencyKey, clientIp).
 */
public record RequestMeta(
        UUID correlationId,
        String idempotencyKey,
        String clientIp
) {}
