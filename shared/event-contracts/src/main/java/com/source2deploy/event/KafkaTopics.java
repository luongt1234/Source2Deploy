package com.source2deploy.event;

/**
 * Centralized Kafka topic names across Source2Deploy microservices.
 */
public final class KafkaTopics {

    private KafkaTopics() {
        // Prevent instantiation
    }

    public static final String PROJECT_EVENTS = "project.events";
    public static final String DEPLOYMENT_EVENTS = "deployment.events";
    public static final String SOURCE_EVENTS = "source.events";
    public static final String ANALYSIS_EVENTS = "analysis.events";
    // Group contracts are isolated from consumers that ignore unknown JSON properties.
    public static final String RELEASE_GROUP_EVENTS = "release.group.events";
    public static final String MANIFEST_ANALYSIS_EVENTS = "manifest.analysis.events";
    public static final String GROUP_INFRASTRUCTURE_EVENTS = "group.infrastructure.events";
    public static final String GROUP_INFRASTRUCTURE_RESULTS = "group.infrastructure.results";
    public static final String GROUP_ROLLOUT_CONTROLS = "group.rollout.controls";
    public static final String GROUP_ROLLOUT_CONTROL_RESULTS = "group.rollout.control.results";
    public static final String GROUP_ROLLOUT_EVENTS = "group.rollout.events";
    public static final String GROUP_RUNTIME_SAMPLES = "group.runtime.samples";
    public static final String GROUP_RUNTIME_ALERTS = "group.runtime.alerts";
    public static final String GROUP_RUNTIME_RESULTS = "group.runtime.results";
    public static final String GROUP_BUILD_EVENTS = "group.build.events";
    public static final String GROUP_REGISTRY_EVENTS = "group.registry.events";
    public static final String BUILD_EVENTS = "build.events";
    public static final String REGISTRY_EVENTS = "registry.events";
    public static final String INFRASTRUCTURE_EVENTS = "infrastructure.events";
    public static final String DEPLOY_EVENTS = "deploy.events";
    public static final String MONITORING_LOGS = "monitoring.logs";

    // Dead Letter Topics
    public static final String PROJECT_EVENTS_DLT = "project.events.DLT";
    public static final String DEPLOYMENT_EVENTS_DLT = "deployment.events.DLT";
    public static final String SOURCE_EVENTS_DLT = "source.events.DLT";
    public static final String ANALYSIS_EVENTS_DLT = "analysis.events.DLT";
    public static final String BUILD_EVENTS_DLT = "build.events.DLT";
    public static final String REGISTRY_EVENTS_DLT = "registry.events.DLT";
    public static final String INFRASTRUCTURE_EVENTS_DLT = "infrastructure.events.DLT";
    public static final String DEPLOY_EVENTS_DLT = "deploy.events.DLT";
}
