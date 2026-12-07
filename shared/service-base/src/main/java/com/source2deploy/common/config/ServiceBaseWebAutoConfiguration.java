package com.source2deploy.common.config;

import com.source2deploy.common.exception.BaseGlobalExceptionHandler;
import com.source2deploy.common.security.CurrentUserArgumentResolver;
import com.source2deploy.common.security.PrincipalResolver;
import com.source2deploy.common.web.filter.CorrelationIdFilter;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ServiceBaseWebAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public CorrelationIdFilter correlationIdFilter() {
        return new CorrelationIdFilter();
    }

    @Bean
    @ConditionalOnMissingBean
    public BaseGlobalExceptionHandler baseGlobalExceptionHandler() {
        return new BaseGlobalExceptionHandler();
    }

    @AutoConfiguration
    @ConditionalOnClass(name = "org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken")
    static class SecurityWebSupport implements WebMvcConfigurer {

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

        @Override
        public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
            resolvers.add(currentUserArgumentResolver(principalResolver()));
        }
    }
}
