package com.source2deploy.buildservice.application.service;

import com.source2deploy.buildservice.domain.model.BuildJob;
import com.source2deploy.buildservice.domain.repository.BuildJobRepository;
import com.source2deploy.common.exception.ResourceNotFoundException;

import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class BuildApplicationService {
    private final BuildJobRepository repository;

    public BuildApplicationService(BuildJobRepository repository) {
        this.repository = repository;
    }

    public BuildJob getJobById(UUID id) {
        return repository
                .findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Build job", id.toString()));
    }
}
