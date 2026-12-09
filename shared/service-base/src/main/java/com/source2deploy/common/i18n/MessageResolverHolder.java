package com.source2deploy.common.i18n;

import java.util.concurrent.atomic.AtomicReference;

/**
 * Cầu nối tĩnh giúp {@code ApiResponse.ok(MessageCode, ...)} tự động phân giải bản dịch
 * trong ngữ cảnh Spring Boot mà vẫn hoạt động an toàn trong pure unit test (fallback về code/default).
 */
public final class MessageResolverHolder {

    private static final AtomicReference<MessageResolver> INSTANCE = new AtomicReference<>();

    private MessageResolverHolder() {}

    public static void set(MessageResolver resolver) {
        INSTANCE.set(resolver);
    }

    public static String resolve(MessageCode code, Object... args) {
        MessageResolver resolver = INSTANCE.get();
        if (resolver == null) {
            return code != null ? code.code() : "";
        }
        return resolver.resolve(code, args);
    }

    public static String resolveKey(String key, String defaultMessage, Object... args) {
        MessageResolver resolver = INSTANCE.get();
        if (resolver == null) {
            return (defaultMessage != null && !defaultMessage.isBlank()) ? defaultMessage : key;
        }
        return resolver.resolveKey(key, defaultMessage, args);
    }
}
