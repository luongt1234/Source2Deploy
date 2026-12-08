package com.source2deploy.common.config;

import com.source2deploy.common.i18n.MessageResolver;
import com.source2deploy.common.i18n.MessageResolverHolder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.MessageSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.support.ReloadableResourceBundleMessageSource;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.i18n.AcceptHeaderLocaleResolver;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * Tự động cấu hình đa ngôn ngữ (i18n: en, vi) dùng chung cho mọi microservice:
 * - Gộp bundle riêng của service (classpath:i18n/messages) trước, fallback sang common-messages.
 * - Đọc header Accept-Language (hỗ trợ vi, en; mặc định en hoặc theo service.i18n.default-locale).
 * - Tích hợp Bean Validation ({validation.key}) với cùng MessageSource.
 */
@AutoConfiguration(beforeName = {
        "org.springframework.boot.autoconfigure.context.MessageSourceAutoConfiguration",
        "org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration",
        "org.springframework.boot.autoconfigure.web.servlet.WebMvcAutoConfiguration"
})
public class ServiceBaseI18nAutoConfiguration {

    @Bean(name = "messageSource")
    @ConditionalOnMissingBean(name = "messageSource")
    public MessageSource serviceBaseMessageSource(
            @Value("${service.i18n.cache-seconds:-1}") int cacheSeconds) {
        ReloadableResourceBundleMessageSource source = new ReloadableResourceBundleMessageSource();
        source.setBasenames("classpath:i18n/messages", "classpath:i18n/common-messages");
        source.setDefaultEncoding(StandardCharsets.UTF_8.name());
        source.setFallbackToSystemLocale(false);
        source.setUseCodeAsDefaultMessage(false);
        source.setCacheSeconds(cacheSeconds);
        return source;
    }

    @Bean
    @ConditionalOnMissingBean
    public MessageResolver messageResolver(MessageSource messageSource) {
        MessageResolver resolver = new MessageResolver(messageSource);
        MessageResolverHolder.set(resolver);
        return resolver;
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    static class ServletLocaleSupport {

        @Bean
        @ConditionalOnMissingBean(LocaleResolver.class)
        public LocaleResolver localeResolver(
                @Value("${service.i18n.default-locale:en}") String defaultLocaleTag) {
            AcceptHeaderLocaleResolver resolver = new AcceptHeaderLocaleResolver();
            Locale defaultLocale = Locale.forLanguageTag(defaultLocaleTag);
            resolver.setDefaultLocale(defaultLocale);
            resolver.setSupportedLocales(List.of(Locale.ENGLISH, Locale.forLanguageTag("vi")));
            return resolver;
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "jakarta.validation.Validator")
    static class ValidationI18nSupport {

        @Bean
        @ConditionalOnMissingBean(LocalValidatorFactoryBean.class)
        public LocalValidatorFactoryBean defaultValidator(MessageSource messageSource) {
            LocalValidatorFactoryBean bean = new LocalValidatorFactoryBean();
            bean.setValidationMessageSource(messageSource);
            return bean;
        }
    }
}
