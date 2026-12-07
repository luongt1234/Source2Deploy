package com.source2deploy.common.web.response;

import com.source2deploy.common.web.filter.CorrelationIdContext;

import java.time.Instant;

/**
 * Chuẩn hóa envelope JSON trả về cho toàn bộ REST API của các microservice Source2Deploy.
 */
public record ApiResponse<T>(
        boolean success,
        String message,
        T data,
        String correlationId,
        Instant timestamp
) {
    public static <T> ApiResponse<T> ok(T data, String message) {
        return new ApiResponse<>(true, message, data, CorrelationIdContext.current(), Instant.now());
    }

    public static <T> ApiResponse<T> ok(T data) {
        return ok(data, "Success");
    }

    public static ApiResponse<Void> okMessage(String message) {
        return ok(null, message);
    }

    public static <T> ApiResponse<T> fail(String message) {
        return new ApiResponse<>(false, message, null, CorrelationIdContext.current(), Instant.now());
    }
}
