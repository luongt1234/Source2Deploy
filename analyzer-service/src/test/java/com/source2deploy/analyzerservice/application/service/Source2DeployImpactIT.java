package com.source2deploy.analyzerservice.application.service;

import com.source2deploy.analyzerservice.domain.detector.ProjectAnalysisEngine;
import com.source2deploy.event.manifest.*;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.time.Instant;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** Run explicitly with the full checkout, including every Dockerfile-specific ignore file. */
class Source2DeployImpactIT {
    @Test void checkoutImpactMatchesMavenConsumers() throws Exception {
        Path repo = Path.of(System.getProperty("s2d.baselineRoot","..")).toAbsolutePath().normalize();
        var source = new ManifestSource(UUID.randomUUID(),UUID.randomUUID(),"a".repeat(40),"b".repeat(64),1);
        var ref = new ManifestAnalysisRef(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID());
        var request = new ManifestAnalysisRequestedEvent(ref,source,"fixture",Instant.now());
        var discovery = new ProjectAnalysisEngine().discover(repo);
        var services = new ManifestPlanner().propose(request,1,discovery).draft().services();
        assertEquals(10,services.size());
        var entries = new TreeMap<String,String>();
        entries.put("pom.xml","root");
        for (var service : services) {
            var plan = service.buildPlan();
            String file = plan.dockerfilePath();
            var rules = Files.readAllLines(repo.resolve(file+".dockerignore"));
            assertTrue(rules.containsAll(Files.readAllLines(repo.resolve(".dockerignore"))));
            assertTrue(rules.contains("!"+plan.appRoot()+"/src"));
            for (var module : service.sourceModules())
                assertTrue(rules.contains("!"+module+"/src"),file+" missing "+module);
            entries.put(file,"recipe");
            entries.put(file+".dockerignore","rules");
            entries.put(plan.appRoot()+"/pom.xml","app");
            entries.put(plan.appRoot()+"/src/main/Example.java","source");
        }
        for (String module : List.of("event-contracts","resource-security","service-base"))
            entries.put("shared/"+module+"/src/main/Example.java","shared");
        var baseline = BuildInputs.fingerprints(repo,entries,services);
        assertEquals(10,baseline.size());
        for (String path : List.of("build-service/src/main/Example.java","shared/event-contracts/src/main/Example.java",
                "shared/resource-security/src/main/Example.java","pom.xml","gateway-service/pom.xml","docs/readme.md")) {
            var modified = new TreeMap<>(entries);
            modified.put(path,"different");
            var after = BuildInputs.fingerprints(repo,modified,services);
            var affected = new TreeSet<>(baseline.keySet());
            affected.removeIf(key -> baseline.get(key).equals(after.get(key)));
            var expected = new TreeSet<>(baseline.keySet());
            if (path.startsWith("build-service/")) expected.retainAll(Set.of("build-service"));
            if (path.startsWith("shared/event-contracts/")) expected.removeAll(Set.of("auth-service","gateway-service"));
            if (path.startsWith("docs/")) expected.clear();
            assertEquals(expected,affected,path);
        }
    }
}
