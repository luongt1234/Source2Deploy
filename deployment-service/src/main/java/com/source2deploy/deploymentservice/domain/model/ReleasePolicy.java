package com.source2deploy.deploymentservice.domain.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.source2deploy.event.manifest.ApprovedRelease;
import com.source2deploy.event.manifest.DeploymentManifest;
import com.source2deploy.event.manifest.ServiceDefinition;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The analyzer's paths and build instructions are bound to the verified archive. */
public final class ReleasePolicy {
    private ReleasePolicy() {}

    public record SourceInput(String sourceKey, String repositoryUrl, String branch, String commitHash) {
        public SourceInput {
            ServiceDefinition.validateKey(sourceKey);
            if (sourceKey.length() > 64
                    || repositoryUrl == null || repositoryUrl.isBlank() || repositoryUrl.length() > 512
                    || branch == null || branch.isBlank() || branch.length() > 100 || branch.startsWith("-")
                    || branch.chars().anyMatch(Character::isISOControl)
                    || (commitHash != null && !commitHash.matches("(?i)[0-9a-f]{40}([0-9a-f]{24})?")))
                throw new IllegalArgumentException("Invalid repository source");
        }
    }

    public record Create(UUID projectId, String repositoryUrl, String branch, String commitHash, String environment,
                         @JsonInclude(JsonInclude.Include.NON_EMPTY) List<SourceInput> sources) {
        public Create(UUID projectId, String repositoryUrl, String branch, String commitHash, String environment) {
            this(projectId, repositoryUrl, branch, commitHash, environment, List.of());
        }

        public Create {
            sources = sources == null ? List.of() : List.copyOf(sources);
            if (projectId == null || environment == null || !environment.matches("[A-Za-z0-9._-]{1,50}"))
                throw new IllegalArgumentException("Invalid release source");
            if (sources.isEmpty()) {
                if (repositoryUrl == null || repositoryUrl.isBlank() || repositoryUrl.length() > 512
                        || branch == null || branch.isBlank() || branch.length() > 100 || branch.startsWith("-")
                        || branch.chars().anyMatch(Character::isISOControl)
                        || (commitHash != null && !commitHash.matches("(?i)[0-9a-f]{40}([0-9a-f]{24})?")))
                    throw new IllegalArgumentException("Invalid release source");
            } else {
                if (sources.size() < 2 || repositoryUrl != null || branch != null || commitHash != null)
                    throw new IllegalArgumentException("Polyrepo release requires two or more distinct sources without top-level repository fields");
                var keys = new java.util.HashSet<String>();
                var urls = new java.util.HashSet<String>();
                for (var src : sources) {
                    if (src == null || !keys.add(src.sourceKey()) || !urls.add(src.repositoryUrl()))
                        throw new IllegalArgumentException("Duplicate sourceKey or repositoryUrl in polyrepo release");
                }
            }
        }

        public boolean polyrepo() {
            return !sources.isEmpty();
        }
    }

    public record Changes(ServiceDefinition.Visibility visibility, ServiceDefinition.Readiness readiness,
                          List<String> readyAfter,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Map<String, String> imageInputs,
                          @JsonInclude(JsonInclude.Include.NON_NULL) Map<String, String> configRefs) {}

    public record Approve(long manifestVersion, List<String> selectedServices, Map<String, Changes> overrides,
                          ApprovedRelease.FailurePolicy failurePolicy, int maxParallelBuilds,
                          @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean rollout,
                          @JsonInclude(JsonInclude.Include.NON_NULL) UUID reuseFromGroupId) {
        public Approve {
            if (manifestVersion < 1 || selectedServices == null || selectedServices.stream().anyMatch(java.util.Objects::isNull)
                    || maxParallelBuilds < 1 || failurePolicy == null)
                throw new IllegalArgumentException("Missing release selection or policy");
            selectedServices = List.copyOf(selectedServices);
            overrides = overrides == null ? Map.of() : Map.copyOf(overrides);
            if (!selectedServices.containsAll(overrides.keySet()))
                throw new IllegalArgumentException("Only selected services can be edited");
        }

        public ApprovedRelease validate(UUID id, String environment, DeploymentManifest draft) {
            if (draft.manifestVersion() != manifestVersion)
                throw new IllegalArgumentException("Wrong manifest version");
            var services = draft.services().stream().map(service -> {
                var plan = service.buildPlan();
                validatePath(plan.appRoot());
                validatePath(plan.buildContext());
                if (plan.dockerfilePath() != null) validatePath(plan.dockerfilePath());
                service.sourceModules().forEach(ReleasePolicy::validatePath);
                if (!inContext(plan.buildContext(), plan.appRoot())
                        || service.sourceModules().stream().anyMatch(path -> !inContext(plan.buildContext(), path))
                        || (plan.dockerfilePath() == null && !plan.buildContext().equals(plan.appRoot()))
                        || (plan.dockerfilePath() != null && plan.dockerfilePath().length() > 255)
                        || service.serviceKey().length() > 128)
                    throw new IllegalArgumentException("Invalid build context");
                var changes = overrides.get(service.serviceKey());
                if (changes == null) return service;
                var inputs = changes.imageInputs() == null ? service.imageInputs() : changes.imageInputs();
                var dependencies = inputs.values().stream().distinct().sorted().toList();
                return new ServiceDefinition(service.serviceKey(), service.kind(), plan, service.sourceModules(),
                        dependencies, changes.readyAfter() == null ? service.readyAfter() : changes.readyAfter(),
                        changes.visibility() == null ? service.visibility() : changes.visibility(),
                        changes.readiness() == null ? service.readiness() : changes.readiness(),
                        changes.configRefs() == null ? service.configRefs() : changes.configRefs(),
                        service.runtimeLinks(), inputs);
            }).toList();
            var approved = new DeploymentManifest(draft.schemaVersion(), manifestVersion, draft.source(), services, draft.sources());
            return new ApprovedRelease(id, approved, environment, selectedServices, failurePolicy, maxParallelBuilds, rollout);
        }
    }

    private static boolean inContext(String context, String path) {
        return context.equals(".") || path.equals(context) || path.startsWith(context + "/");
    }

    private static void validatePath(String path) {
        if (path.equals(".")) return;
        for (String segment : path.split("/", -1)) {
            if (segment.isBlank() || segment.equals(".") || segment.equals("..") || segment.contains("$"))
                throw new IllegalArgumentException("Unresolved or unnormalized path");
        }
    }
}
