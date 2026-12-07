package com.source2deploy.buildservice.application.port.output;

import com.source2deploy.buildservice.domain.model.ContainerImage;

public interface RegistryEventPublisherPort {
    void publishImagePushed(ContainerImage image);
}
