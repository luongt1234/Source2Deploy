package com.source2deploy.common.i18n;

import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;

import java.util.Locale;

/**
 * Tiện ích phân giải chuỗi thông điệp theo {@link Locale} hiện tại của request (Accept-Language).
 */
public class MessageResolver {

    private final MessageSource messageSource;

    public MessageResolver(MessageSource messageSource) {
        this.messageSource = messageSource;
    }

    public String resolve(MessageCode messageCode, Object... args) {
        if (messageCode == null) {
            return "";
        }
        return resolveKey(messageCode.messageKey(), messageCode.code(), args);
    }

    public String resolveKey(String messageKey, String defaultMessage, Object... args) {
        if (messageKey == null || messageKey.isBlank()) {
            return defaultMessage != null ? defaultMessage : "";
        }
        Locale locale = LocaleContextHolder.getLocale();
        String fallback = (defaultMessage != null && !defaultMessage.isBlank()) ? defaultMessage : messageKey;
        return messageSource.getMessage(messageKey, args, fallback, locale);
    }

    public String resolveKey(String messageKey, Locale locale, String defaultMessage, Object... args) {
        if (messageKey == null || messageKey.isBlank()) {
            return defaultMessage != null ? defaultMessage : "";
        }
        Locale effectiveLocale = locale != null ? locale : LocaleContextHolder.getLocale();
        String fallback = (defaultMessage != null && !defaultMessage.isBlank()) ? defaultMessage : messageKey;
        return messageSource.getMessage(messageKey, args, fallback, effectiveLocale);
    }
}
