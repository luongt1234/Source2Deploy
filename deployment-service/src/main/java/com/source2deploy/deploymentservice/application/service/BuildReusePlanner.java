package com.source2deploy.deploymentservice.application.service;

import com.source2deploy.deploymentservice.domain.model.ReleaseGroup;
import com.source2deploy.deploymentservice.domain.model.ReleaseGroup.Reuse;
import com.source2deploy.deploymentservice.domain.model.ReleaseGroup.Reuse.Reason;
import com.source2deploy.deploymentservice.infrastructure.persistence.ReleaseStore;
import com.source2deploy.deploymentservice.infrastructure.registry.BuildImageLookup;
import com.source2deploy.event.analysis.BuildPlanDto;
import com.source2deploy.event.manifest.*;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class BuildReusePlanner {
    private final ReleaseStore store;
    private final BuildImageLookup registry;

    public BuildReusePlanner(ReleaseStore store, BuildImageLookup registry) {
        this.store = store;
        this.registry = registry;
    }

    Reuse plan(ReleaseGroup group, ManifestProposedEvent proposal, ApprovedRelease approval, UUID baselineId) {
        if (baselineId==null) return null;
        var selected = approval.selectedServices();
        // Rollout signatures are bound to this exact job, group and snapshot.
        if (approval.rollout()) return new Reuse(baselineId,Reason.ROLLOUT,selected,Map.of());
        if (!registry.trusted(group)) return new Reuse(baselineId,Reason.UNTRUSTED,selected,Map.of());
        var baseline = store.baseline(baselineId,group).orElse(null);
        if (baseline==null) return new Reuse(baselineId,Reason.BASELINE_UNAVAILABLE,selected,Map.of());
        var prior = store.approval(baseline);
        var old = store.proposal(baseline);
        var unknown = new Reuse(baselineId,Reason.INPUTS_UNKNOWN,selected,Map.of());
        if (prior==null || old==null || !prior.releaseGroupId().equals(baselineId)
                || !baseline.source().equals(prior.manifest().source()) || !baseline.source().equals(old.draft().source())
                || !prior.selectedServices().containsAll(selected)) return unknown;
        var rebuild = affected(approval,proposal.buildFingerprints(),prior,old.buildFingerprints());
        if (rebuild==null) return unknown;

        var children = store.children(baselineId).stream().collect(Collectors.toMap(
                ReleaseGroup.Child::serviceKey,Function.identity()));
        var previous = store.reuse(baselineId);
        var jobs = new TreeMap<String,UUID>();
        // Bound registry I/O during the approval transaction, before reserving any scheduler slots.
        long start = System.nanoTime();
        for (var key : selected) {
            if (rebuild.contains(key)) continue;
            var child = children.get(key);
            if (child==null || !"BUILD_SUCCEEDED".equals(child.status())) return unknown;
            UUID job = child.buildJobId();
            if (job==null && previous!=null) job = previous.reusedJobs().get(key);
            if (job==null || !store.matchesOrigin(group,child,job)) return unknown;
            if (System.nanoTime()-start > 3_000_000_000L || !registry.available(group,child))
                return new Reuse(baselineId,Reason.REGISTRY_UNVERIFIED,selected,Map.of());
            jobs.put(key,job);
        }
        return new Reuse(baselineId,Reason.COMPARED,selected.stream().filter(rebuild::contains).toList(),jobs);
    }

    static Set<String> affected(ApprovedRelease current, Map<String,String> hashes,
                                ApprovedRelease previous, Map<String,String> oldHashes) {
        var before = previous.manifest().services().stream()
                .collect(Collectors.toMap(ServiceDefinition::serviceKey,Function.identity()));
        var selected = Set.copyOf(current.selectedServices());
        var changed = new HashSet<String>();
        var consumers = new HashMap<String,List<String>>();
        for (var service : current.manifest().services()) {
            String key = service.serviceKey();
            if (!selected.contains(key)) continue;
            var old = before.get(key);
            if (old==null || !valid(hashes.get(key)) || !valid(oldHashes.get(key))) return null;
            if (!hashes.get(key).equals(oldHashes.get(key)) || !samePlan(service.buildPlan(),old.buildPlan())
                    || !service.sourceModules().equals(old.sourceModules())
                    || !service.imageInputs().equals(old.imageInputs())
                    || !service.buildDependsOn().equals(old.buildDependsOn())) changed.add(key);
            for (var dependency : service.buildDependsOn())
                consumers.computeIfAbsent(dependency,k -> new ArrayList<>()).add(key);
        }
        var pending = new ArrayDeque<>(changed);
        while (!pending.isEmpty()) {
            for (var key : consumers.getOrDefault(pending.removeFirst(),List.of()))
                if (changed.add(key)) pending.addLast(key);
        }
        return changed;
    }

    private static boolean valid(String hash) {
        return hash!=null && hash.matches("v1:[0-9a-f]{64}");
    }

    private static boolean samePlan(BuildPlanDto a, BuildPlanDto b) {
        // Snapshot identity changes on every fetch. Compare every other build instruction.
        return a.equals(new BuildPlanDto(b.schemaVersion(),a.sourceSnapshotId(),b.appRoot(),b.buildContext(),
                b.mode(),b.dockerfilePath(),b.buildConfiguration(),b.targetPort()));
    }
}
