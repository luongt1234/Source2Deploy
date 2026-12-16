package com.source2deploy.common.web.response;

import com.source2deploy.common.web.filter.CorrelationIdContext;

import java.time.Instant;
import java.util.List;

/**
 * Chuẩn hóa format lỗi HTTP trả về từ {@code BaseGlobalExceptionHandler}.
 */
public record ErrorResponse(
        Instant timestamp,
        int status,
        String code,
        String message,
        String path,
        String correlationId,
        List<String> details
) {
    public static ErrorResponse of(int status, String code, String message, String path, List<String> details) {
        return new ErrorResponse(
                Instant.now(),
                status,
                code,
                message,
                path,
                CorrelationIdContext.current(),
                details != null ? List.copyOf(details) : List.of()
        );
    }
}
