package com.source2deploy.common.config;

import com.source2deploy.common.exception.BaseGlobalExceptionHandler;
import com.source2deploy.common.i18n.MessageResolver;
import com.source2deploy.common.security.CurrentUserArgumentResolver;
import com.source2deploy.common.security.PrincipalResolver;
import com.source2deploy.common.web.filter.CorrelationIdFilter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

@AutoConfiguration(after = ServiceBaseI18nAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ServiceBaseWebAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public CorrelationIdFilter correlationIdFilter() {
        return new CorrelationIdFilter();
    }

    @Bean
    @ConditionalOnMissingBean
    public BaseGlobalExceptionHandler baseGlobalExceptionHandler(ObjectProvider<MessageResolver> messageResolverProvider) {
        return new BaseGlobalExceptionHandler(messageResolverProvider.getIfAvailable());
    }

    @Configuration(proxyBeanMethods = false)
    static class SecurityWebSupport {

        @Bean
        @ConditionalOnMissingBean
        public PrincipalResolver principalResolver() {
            return new PrincipalResolver();
        }

        @Bean
        @ConditionalOnMissingBean
        public CurrentUserArgumentResolver currentUserArgumentResolver(PrincipalResolver principalResolver) {
            return new CurrentUserArgumentResolver(principalResolver);
        }

        @Bean
        public WebMvcConfigurer currentUserWebMvcConfigurer(CurrentUserArgumentResolver resolver) {
            return new WebMvcConfigurer() {
                @Override
                public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
                    resolvers.add(resolver);
                }
            };
        }
    }
}
