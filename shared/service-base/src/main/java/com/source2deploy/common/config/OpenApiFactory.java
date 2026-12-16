package com.source2deploy.common.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;

public final class OpenApiFactory {

    private OpenApiFactory() {}

    public static OpenAPI create(String title, String description, String version) {
        return new OpenAPI()
                .info(new Info()
                        .title(title)
                        .description(description)
                        .version(version != null ? version : "1.0.0")
                        .contact(new Contact().name("Source2Deploy Team")));
    }
}
