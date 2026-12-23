package com.source2deploy.monitoringservice.application.service;

import com.source2deploy.monitoringservice.domain.model.DeploymentLog;
import com.source2deploy.monitoringservice.domain.repository.DeploymentLogRepository;

import com.source2deploy.event.build.ReleaseBuildProgressEvent;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public class MonitoringApplicationService {

    private final DeploymentLogRepository repository;

    public MonitoringApplicationService(DeploymentLogRepository repository) {
        this.repository = repository;
    }

    public DeploymentLog recordLog(UUID deploymentId, String serviceName, String level, String message) {
        DeploymentLog log = DeploymentLog.create(deploymentId, serviceName, level, message);
        return repository.save(log);
    }

    public void recordProgress(UUID eventId, Instant at, ReleaseBuildProgressEvent p) {
        String message = "group=" + p.releaseGroupId() + " service=" + p.serviceKey() + " attempt=" + p.attempt()
                + " job=" + p.jobId() + " status=" + p.status() + " groupStatus=" + p.groupStatus()
                + " counts=" + p.statusCounts() + " blockers=" + p.blockingServices();
        repository.save(new DeploymentLog(eventId, p.deploymentId(), "ReleaseBuild",
                "FAILED".equals(p.status()) ? "ERROR" : "INFO", message, at));
    }

    public List<DeploymentLog> getLogs(UUID deploymentId) {
        return repository.findByDeploymentId(deploymentId);
    }
}
