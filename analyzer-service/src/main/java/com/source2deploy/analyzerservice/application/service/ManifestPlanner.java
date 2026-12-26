package com.source2deploy.analyzerservice.application.service;

import com.source2deploy.analyzerservice.application.port.output.SourceArtifactReaderPort.ArtifactWorkspace;
import com.source2deploy.analyzerservice.domain.detector.ProjectAnalysisEngine;
import com.source2deploy.analyzerservice.domain.model.PlanningException;
import com.source2deploy.analyzerservice.domain.model.RepositoryComponent;
import com.source2deploy.event.manifest.DeploymentManifest;
import com.source2deploy.event.manifest.ManifestAnalysisRequestedEvent;
import com.source2deploy.event.manifest.ManifestProposedEvent;
import com.source2deploy.event.manifest.ManifestProposedEvent.Finding;
import com.source2deploy.event.manifest.ServiceDefinition;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Assemble a proposal from a single verified snapshot. This does not approve or enqueue work. */
public final class ManifestPlanner {
    public ManifestProposedEvent propose(ManifestAnalysisRequestedEvent request, long version,
                                         ProjectAnalysisEngine.Discovery discovery) {
        return propose(request, version, discovery, null);
    }

    public ManifestProposedEvent propose(ManifestAnalysisRequestedEvent request, long version,
                                         ProjectAnalysisEngine.Discovery discovery, ArtifactWorkspace workspace) {
        var services = new ArrayList<ServiceDefinition>();
        var findings = new ArrayList<Finding>();
        for (var component : discovery.components()) {
            String root = component.appRoot();
            var layout = discovery.layout(root);
            if (!component.deployable()) {
                findings.add(new Finding(root, root, component.kind().name(), component.confidence(),
                        List.of(component.reason()), component.requiresConfirmation() ? List.of("kind") : List.of()));
                continue;
            }
            var outcome = discovery.select(request.source().sourceSnapshotId(), root);
            if (!outcome.success()) throw new PlanningException(outcome.errorCode(), outcome.errorMessage());
            var links = layout.links().stream().map(link -> new ServiceDefinition.RuntimeLink(
                    link.target(), link.relation(), link.evidencePath(), link.requiredStart())).toList();
            var kind = component.kind() == RepositoryComponent.Kind.WORKER
                    ? ServiceDefinition.Kind.WORKER : ServiceDefinition.Kind.APPLICATION;
            services.add(new ServiceDefinition(layout.serviceKey(), kind,
                    BuildPlanMapper.toDto(outcome.result().buildPlan()), layout.sourceModules(), layout.buildDependsOn(),
                    layout.readyAfter(), ServiceDefinition.Visibility.INTERNAL, null, Map.of(), links));
            findings.add(new Finding(root, layout.evidencePath(), layout.origin(), component.confidence(),
                    List.of(), List.of("visibility", "readiness", "configRefs")));
            if (!layout.sourceModules().isEmpty()) {
                boolean isDotNet = "dotnet".equals(outcome.result().buildTool());
                String evidencePath = isDotNet ? root : (root.equals(".") ? "pom.xml" : root + "/pom.xml");
                String sourceOrigin = isDotNet ? "DOTNET_PROJECT_REFERENCES" : "MAVEN_MODULES";
                findings.add(new Finding(root, evidencePath, sourceOrigin, component.confidence(), List.of(), List.of()));
            }
            if (layout.dependenciesConfirmed())
                findings.add(new Finding(root, root, "CONFIRMED_DEPENDENCIES", 100, List.of(), List.of()));
        }
        if (services.isEmpty()) throw new PlanningException("UNSUPPORTED_STACK", "No deployable services");
        var draft = new DeploymentManifest(DeploymentManifest.CURRENT_SCHEMA_VERSION, version, request.source(), services);
        return new ManifestProposedEvent(request.analysis(), draft, findings, Instant.now(),
                workspace == null ? Map.of() : BuildInputs.fingerprints(workspace.root(),workspace.verifiedEntries(),services));
    }
}
