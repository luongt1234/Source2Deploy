package com.source2deploy.common.config;

import io.swagger.v3.oas.models.OpenAPI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@ConditionalOnClass(OpenAPI.class)
public class ServiceBaseOpenApiAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(OpenAPI.class)
    public OpenAPI defaultServiceOpenApi(
            @Value("${spring.application.name:source2deploy-service}") String appName,
            @Value("${service.openapi.description:Source2Deploy Microservice API}") String description,
            @Value("${service.openapi.version:1.0.0}") String version) {
        return OpenApiFactory.create(appName + " API", description, version);
    }
}
