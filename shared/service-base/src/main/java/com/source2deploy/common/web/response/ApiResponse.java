package com.source2deploy.common.web.response;

import com.source2deploy.common.i18n.CommonMessageCode;
import com.source2deploy.common.i18n.MessageCode;
import com.source2deploy.common.i18n.MessageResolverHolder;
import com.source2deploy.common.web.filter.CorrelationIdContext;

import java.time.Instant;

/**
 * Chuẩn hóa envelope JSON trả về cho toàn bộ REST API của các microservice Source2Deploy.
 * Luôn đi kèm {@code code} ổn định và {@code message} đã phân giải theo ngôn ngữ request (vi/en).
 */
public record ApiResponse<T>(
        boolean success,
        String code,
        String message,
        T data,
        String correlationId,
        Instant timestamp
) {
    public static <T> ApiResponse<T> ok(T data, MessageCode messageCode, Object... args) {
        MessageCode effective = messageCode != null ? messageCode : CommonMessageCode.SUCCESS;
        String resolved = MessageResolverHolder.resolve(effective, args);
        return new ApiResponse<>(true, effective.code(), resolved, data, CorrelationIdContext.current(), Instant.now());
    }

    public static <T> ApiResponse<T> ok(T data) {
        return ok(data, CommonMessageCode.SUCCESS);
    }

    public static <T> ApiResponse<T> ok(T data, String message) {
        return new ApiResponse<>(true, CommonMessageCode.SUCCESS.code(), message, data,
                CorrelationIdContext.current(), Instant.now());
    }

    public static ApiResponse<Void> okMessage(MessageCode messageCode, Object... args) {
        return ok(null, messageCode, args);
    }

    public static ApiResponse<Void> okMessage(String message) {
        return ok(null, message);
    }

    public static <T> ApiResponse<T> fail(MessageCode messageCode, Object... args) {
        MessageCode effective = messageCode != null ? messageCode : CommonMessageCode.BAD_REQUEST;
        String resolved = MessageResolverHolder.resolve(effective, args);
        return new ApiResponse<>(false, effective.code(), resolved, null, CorrelationIdContext.current(), Instant.now());
    }

    public static <T> ApiResponse<T> fail(String message) {
        return new ApiResponse<>(false, CommonMessageCode.BAD_REQUEST.code(), message, null,
                CorrelationIdContext.current(), Instant.now());
    }
}
