package com.source2deploy.buildservice.infrastructure.runner;

import static org.junit.jupiter.api.Assertions.*;

import com.source2deploy.buildservice.application.port.output.BuildRunner.Failure;
import com.source2deploy.buildservice.domain.model.BuildValidation;
import com.source2deploy.event.analysis.*;
import com.source2deploy.event.build.BuildRequestedEvent;

import org.apache.commons.compress.archivers.tar.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.zip.GZIPOutputStream;

class RecipeTest {
    @TempDir Path dir;
    UUID snapshot = UUID.randomUUID();

    BuildRequestedEvent request(BuildPlanDto plan) {
        return new BuildRequestedEvent(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                snapshot,
                "repo",
                "main",
                "hash",
                "s3://bucket/key",
                null,
                "maven",
                plan,
                Instant.now(),
                "a".repeat(64),
                123L,
                Instant.now().plusSeconds(60));
    }

    @Test
    void validatesPlanVersionSnapshotAndPaths() {
        var good = BuildPlanDto.existingDockerfile(snapshot, "api", "api", "api/Dockerfile", 8080);
        assertNull(BuildValidation.error(request(good), true));
        for (var bad :
                List.of(
                        new BuildPlanDto(
                                3, snapshot, ".", ".", good.mode(), "Dockerfile", null, 8080),
                        BuildPlanDto.existingDockerfile(
                                UUID.randomUUID(), ".", ".", "Dockerfile", 8080),
                        BuildPlanDto.existingDockerfile(
                                snapshot, ".", "../outside", "Dockerfile", 8080),
                        BuildPlanDto.existingDockerfile(snapshot, ".", ".", "C:/Dockerfile", 8080),
                        BuildPlanDto.existingDockerfile(snapshot, ".", ".", "Dockerfile", 65536),
                        BuildPlanDto.generatedConfig(snapshot, ".", ".", null, 80))) {
            assertNotNull(BuildValidation.error(request(bad), true));
        }
    }

    @Test
    void resolvesDockerfileRelativeToSnapshot() throws Exception {
        Path ctx = Files.createDirectories(dir.resolve("repo/api/docker"));
        var cmd =
                request(
                        BuildPlanDto.existingDockerfile(
                                snapshot, "api", "api", "api/docker/Dockerfile", 80));
        assertThrows(Failure.class, () -> DockerRecipe.prepare(cmd, dir));
        Files.writeString(ctx.resolve("Dockerfile"), "FROM scratch");
        var recipe = DockerRecipe.prepare(cmd, dir);
        assertEquals(ctx.getParent(), recipe.context());
        assertEquals(ctx.resolve("Dockerfile"), recipe.dockerfile());
    }

    @Test
    void reactorContextAndGeneratedRecipesHaveDifferentRequirements() throws Exception {
        var api = Files.createDirectories(dir.resolve("repo/api"));
        Files.writeString(api.resolve("Dockerfile"), "FROM alpine\nCOPY common /common");
        var plan = BuildPlanDto.existingDockerfile(snapshot, "api", ".", "api/Dockerfile", 80);
        var recipe = DockerRecipe.prepare(request(plan), dir);
        assertEquals(dir.resolve("repo"), recipe.context());
        assertEquals(api.resolve("Dockerfile"), recipe.dockerfile());
        var cfg = new BuildConfigurationDto("node:22-alpine", "npm ci", "npm start", 80, Map.of());
        assertEquals("GENERATED_CONTEXT_REQUIRES_DOCKERFILE",
                BuildValidation.error(request(BuildPlanDto.generatedConfig(snapshot, "api", ".", cfg, 80)), true));
        assertNotNull(BuildValidation.error(request(BuildPlanDto.existingDockerfile(
                snapshot, "api", "other", "api/Dockerfile", 80)), true));
        assertThrows(Failure.class, () -> DockerRecipe.prepare(request(BuildPlanDto.existingDockerfile(
                snapshot, "../outside", ".", "api/Dockerfile", 80)), dir));
    }

    @Test
    void rejectsUnknownTemplateAndMissingLock() throws Exception {
        Files.createDirectories(dir.resolve("repo"));
        for (String image : List.of("node:22-alpine", "node:22-alpine\nCOPY . /")) {
            var cfg = new BuildConfigurationDto(image, "npm ci", "npm start", 80, Map.of());
            var cmd = request(BuildPlanDto.generatedConfig(snapshot, ".", ".", cfg, 80));
            assertThrows(Failure.class, () -> DockerRecipe.prepare(cmd, dir));
        }
    }

    @Test
    void rejectsCorruptBytesAndInterruptedTransfer() {
        assertThrows(
                Failure.class,
                () ->
                        SnapshotReader.copyVerified(
                                new ByteArrayInputStream(new byte[1]),
                                dir.resolve("bad"),
                                1,
                                "abc",
                                () -> true));
        assertThrows(
                Failure.class,
                () ->
                        SnapshotReader.copyVerified(
                                new ByteArrayInputStream(new byte[2]),
                                dir.resolve("big"),
                                1,
                                "abc",
                                () -> true));
        assertThrows(
                Failure.class,
                () ->
                        SnapshotReader.copyVerified(
                                new ByteArrayInputStream(new byte[2]),
                                dir.resolve("cancel"),
                                2,
                                "abc",
                                () -> false));
    }

    @Test
    void refusesTraversalAndLinks() throws Exception {
        Path dest = Files.createDirectory(dir.resolve("output"));
        for (var item :
                List.of(
                        new TarArchiveEntry("../bad"),
                        new TarArchiveEntry("link", TarConstants.LF_SYMLINK),
                        new TarArchiveEntry("link", TarConstants.LF_LINK))) {
            var tgz = dir.resolve("test.tgz");
            try (var tar =
                    new TarArchiveOutputStream(new GZIPOutputStream(Files.newOutputStream(tgz)))) {
                tar.putArchiveEntry(item);
                tar.closeArchiveEntry();
            }
            assertThrows(Failure.class, () -> SnapshotReader.extract(tgz, dest, () -> true));
            assertFalse(Files.exists(dir.resolve("bad")));
        }
    }
}
