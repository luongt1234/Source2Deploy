package com.source2deploy.common.web.filter;

import org.slf4j.MDC;

/**
 * Helper lưu và đọc X-Correlation-ID trong SLF4J MDC xuyên suốt vòng đời request.
 */
public final class CorrelationIdContext {

    public static final String HEADER_NAME = "X-Correlation-ID";
    public static final String MDC_KEY = "correlationId";

    private CorrelationIdContext() {}

    public static String current() {
        return MDC.get(MDC_KEY);
    }

    public static void set(String correlationId) {
        if (correlationId != null && !correlationId.isBlank()) {
            MDC.put(MDC_KEY, correlationId.trim());
        }
    }

    public static void clear() {
        MDC.remove(MDC_KEY);
    }
}
