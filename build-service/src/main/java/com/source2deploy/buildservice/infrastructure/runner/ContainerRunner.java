package com.source2deploy.buildservice.infrastructure.runner;

import com.source2deploy.buildservice.application.port.output.BuildRunner;
import com.source2deploy.common.registry.RegistryAccess;
import com.source2deploy.event.build.BuildRequestedEvent;
import com.source2deploy.event.build.BuildGroupRef;

import org.springframework.util.FileSystemUtils;

import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

public final class ContainerRunner implements BuildRunner {
    private final String mode;
    private final SnapshotReader reader;
    private final OciRegistry registry;
    private final String builder;
    private final String prefix;
    private final SignedPublisher signer;
    private final Path credentialsDir;
    private final boolean verifyHarborRetention;
    private final URI registryEndpoint;

    ContainerRunner(
            String mode,
            SnapshotReader reader,
            OciRegistry registry,
            String builder,
            String prefix, SignedPublisher signer) {
        this(mode, reader, registry, builder, prefix, signer, null, false, null);
    }

    ContainerRunner(
            String mode,
            SnapshotReader reader,
            OciRegistry registry,
            String builder,
            String prefix,
            SignedPublisher signer,
            Path credentialsDir,
            boolean verifyHarborRetention,
            URI registryEndpoint) {
        this.signer = signer;
        this.mode = mode;
        this.reader = reader;
        this.registry = registry;
        this.builder = builder;
        this.prefix = prefix;
        this.credentialsDir = credentialsDir;
        this.verifyHarborRetention = verifyHarborRetention;
        this.registryEndpoint = registryEndpoint;
    }

    public String mode() {
        return mode;
    }

    public Image run(BuildRequestedEvent request, Context context) {
        Path dir = null;
        try {
            context.checkpoint();
            var group = request.group();
            OciRegistry publisher;
            String harborBasic = null;
            if (signer != null) {
                publisher = registry.authenticated(signer, request);
            } else if ("harbor".equals(mode)) {
                try {
                    harborBasic = RegistryAccess.credentials(
                            registryEndpoint, credentialsDir.resolve(request.projectId() + ".basic"));
                } catch (IOException missing) {
                    throw new Failure("REGISTRY_ACCESS_DENIED", false);
                }
                publisher = registry.withCredentials(harborBasic);
                if (verifyHarborRetention) {
                    publisher.verifyHarborRetention(prefix, harborBasic);
                }
            } else {
                publisher = registry;
            }
            String repository = group == null ? prefix + "/" + request.projectId()
                    : group.repository(prefix, request.projectId());
            String tag = group == null ? "job-" + request.buildJobId()
                    : BuildGroupRef.tag(request.commitHash(), request.buildJobId());
            for (String image : request.imageInputs().values()) {
                String scope = registry.authority() + "/" + prefix + "/" + request.projectId() + "/";
                if (!image.startsWith(scope) || image.indexOf('/', scope.length()) >= 0)
                    throw new Failure("INVALID_IMAGE_INPUT", false);
            }
            dir = Files.createTempDirectory("s2d-build-");
            Files.writeString(dir.resolve(".s2d-job"), request.buildJobId().toString());
            Path tar = dir.resolve("image.tar");
            String logs = "Resumed registry publication";
            if (context.intent() == null) {
                context.log("FETCHING_SNAPSHOT");
                context.checkpoint();
                reader.fetch(request, dir, context::active);
                var recipe = DockerRecipe.prepare(request, dir);
                context.log("BUILDING_IMAGE");
                context.checkpoint();
                logs = "isolated".equals(mode)
                        ? IsolatedBuilder.build(recipe, tar, context, request.imageInputs())
                        : build(recipe, tar, context, request.imageInputs());
            }
            context.log("PUBLISHING_IMAGE");
            context.checkpoint();
            return publisher.publish(tar, repository, tag, context, logs, signer, request);
        } catch (IOException ex) {
            throw new Failure("BUILD_IO_ERROR", true);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new Failure("BUILD_INTERRUPTED", true);
        } finally {
            if (dir != null) {
                try {
                    FileSystemUtils.deleteRecursively(dir);
                } catch (IOException ex) {
                    org.slf4j.LoggerFactory.getLogger(getClass())
                            .warn("Workspace cleanup failed for {}", request.buildJobId());
                }
            }
        }
    }

    private String build(DockerRecipe recipe, Path tar, Context context, Map<String, String> inputs)
            throws IOException, InterruptedException {
        var args = new ArrayList<>(List.of("docker", "buildx", "build"));
        if (!builder.isBlank()) args.addAll(List.of("--builder", builder));
        inputs.forEach((key, image) -> args.addAll(List.of("--build-arg", key + "=" + image)));
        args.addAll(
                List.of(
                        "--progress=plain",
                        "--provenance=false",
                        "--sbom=false",
                        "--platform=linux/amd64",
                        "--output",
                        "type=oci,dest=" + tar,
                        "--file",
                        recipe.dockerfile().toString(),
                        recipe.context().toString()));
        var process = new ProcessBuilder(args).redirectErrorStream(true);
        process.environment()
                .keySet()
                .removeIf(
                        k ->
                                k.startsWith("AWS_")
                                        || k.startsWith("STORAGE_")
                                        || k.contains("PASSWORD")
                                        || k.contains("TOKEN")
                                        || k.contains("SECRET"));
        if (!context.active()) throw new Failure("BUILD_INTERRUPTED", false);
        Process child = process.start();
        // Never persist output from arbitrary Dockerfile commands.
        var drain =
                Thread.startVirtualThread(
                        () -> {
                            try (var stream = child.getInputStream()) {
                                stream.transferTo(OutputStream.nullOutputStream());
                            } catch (IOException ignored) {
                                /* process terminated */
                            }
                        });
        try {
            while (!child.waitFor(1, TimeUnit.SECONDS)) {
                if (!context.active()) throw new Failure("BUILD_INTERRUPTED", false);
            }
            if (child.exitValue() != 0) throw new Failure("DOCKER_BUILD_FAILED", false);
            return "Snapshot verified. BuildKit exported OCI image. Registry digest verified.";
        } finally {
            if (child.isAlive()) {
                child.descendants().forEach(ProcessHandle::destroyForcibly);
                child.destroyForcibly();
            }
            drain.join(1000);
        }
    }
}
