package com.source2deploy.analyzerservice.application.service;

import com.source2deploy.analyzerservice.infrastructure.storage.TarGzSafeExtractor;
import com.source2deploy.event.analysis.BuildPlanDto;
import com.source2deploy.event.manifest.ServiceDefinition;
import org.apache.commons.compress.archivers.tar.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class BuildInputsTest {
    @TempDir Path parent;
    private final Map<String,String> files = new TreeMap<>(Map.of(
            "api/Dockerfile","FROM scratch\nCOPY shared /lib\nCOPY api/ /api/\n",
            "shared/x","shared", "worker/Dockerfile","FROM scratch\nCOPY . .\n", "worker/data","worker"));

    private ServiceDefinition service(String key, String context) {
        return new ServiceDefinition(key,ServiceDefinition.Kind.APPLICATION,
                BuildPlanDto.existingDockerfile(UUID.randomUUID(),key,context,key+"/Dockerfile",8080),
                key.equals("api") ? List.of("shared") : List.of(),List.of(),List.of(),
                ServiceDefinition.Visibility.INTERNAL,null,Map.of());
    }

    private Map<String,String> fingerprints(boolean executable) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var tar = new TarArchiveOutputStream(new GZIPOutputStream(out))) {
            for (var file : files.entrySet()) {
                byte[] bytes = file.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                var item = new TarArchiveEntry(file.getKey());
                item.setSize(bytes.length);
                if (executable && file.getKey().equals("shared/x")) item.setMode(0755);
                tar.putArchiveEntry(item);
                tar.write(bytes);
                tar.closeArchiveEntry();
            }
        }
        var root = Files.createTempDirectory(parent,"source");
        var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(out.toByteArray()));
        var index = new TarGzSafeExtractor().extractVerified(new ByteArrayInputStream(out.toByteArray()),
                root,hash,(long)out.size());
        return BuildInputs.fingerprints(root,index,List.of(service("api","."),service("worker","worker")));
    }

    @Test void sharedSourcesAndModesInvalidateOnlyConsumers() throws Exception {
        var first = fingerprints(false);
        assertEquals(Set.of("api","worker"),first.keySet());
        assertEquals(first,fingerprints(false));
        assertNotEquals(first.get("api"),fingerprints(true).get("api"));
        files.put("shared/x","changed");
        var next = fingerprints(false);
        assertNotEquals(first.get("api"),next.get("api"));
        assertEquals(first.get("worker"),next.get("worker"));
        files.put("shared/y",files.remove("shared/x"));
        assertNotEquals(next.get("api"),fingerprints(false).get("api"));
        files.put("worker/data","new");
        assertNotEquals(first.get("worker"),fingerprints(false).get("worker"));
        files.put(".dockerignore","foo");
        var ignore = fingerprints(false);
        files.remove(".dockerignore");
        assertNotEquals(ignore.get("api"),fingerprints(false).get("api"));
    }

    @Test void dockerfileSpecificAllowListNarrowsRootAndUnknownExceptionsFailClosed() throws Exception {
        files.put("api/Dockerfile","FROM maven\nCOPY . .\nRUN mvn -pl api -am package\n");
        files.put("api/Dockerfile.dockerignore","**\n!pom.xml\n!**/pom.xml\n!api/src\n!shared\n");
        var old = fingerprints(false);
        files.put("worker/data","new");
        assertEquals(old.get("api"),fingerprints(false).get("api"));
        files.put("worker/pom.xml","new pom");
        assertNotEquals(old.get("api"),fingerprints(false).get("api"));
        files.put("api/Dockerfile.dockerignore","**\n!*/src/**\n");
        var all = fingerprints(false);
        files.put("worker/data","new again");
        assertNotEquals(all.get("api"),fingerprints(false).get("api"));
    }

    @Test void unprovenCopyScopeUsesEntireContext() throws Exception {
        for (var instruction : List.of("COPY . .","COPY *.txt /","RUN --mount=type=bind,target=/ctx cat /ctx/file",
                "ADD foo /","COPY $SRC /","# syntax=custom","RUN echo hi \\","ONBUILD COPY . /")) {
            files.put("api/Dockerfile","FROM scratch\nCOPY shared /lib\n"+instruction+"\n");
            var old = fingerprints(false);
            files.put("worker/data",UUID.randomUUID().toString());
            assertNotEquals(old.get("api"),fingerprints(false).get("api"),instruction);
        }
        assertTrue(BuildInputs.fingerprints(parent,Map.of(),List.of(service("api","."))).isEmpty());
    }
}
