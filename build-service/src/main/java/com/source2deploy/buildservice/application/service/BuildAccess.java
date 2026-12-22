package com.source2deploy.buildservice.application.service;

import com.source2deploy.buildservice.application.port.output.BuildWorkStore;
import com.source2deploy.common.exception.ForbiddenException;
import com.source2deploy.common.i18n.CommonMessageCode;

import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class BuildAccess {
    private final BuildWorkStore store;

    public BuildAccess(BuildWorkStore store) {
        this.store = store;
    }

    public BuildWorkStore.Details check(UUID id, String subject) {
        var details = store.details(id);
        if (details.owner() != null && !details.owner().equals(subject)) {
            throw new ForbiddenException(CommonMessageCode.FORBIDDEN);
        }
        return details;
    }
}
