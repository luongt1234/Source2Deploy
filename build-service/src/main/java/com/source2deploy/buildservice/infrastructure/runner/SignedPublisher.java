package com.source2deploy.buildservice.infrastructure.runner;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.source2deploy.buildservice.application.port.output.BuildRunner.Context;
import com.source2deploy.buildservice.application.port.output.BuildRunner.Failure;
import com.source2deploy.common.registry.RegistryAccess;
import com.source2deploy.event.build.BuildRequestedEvent;
import com.source2deploy.event.build.ImageEvidence;
import com.source2deploy.event.manifest.ManifestSource;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

final class SignedPublisher {
    private final ObjectMapper json;
    private final Path keys;
    private final Path evidence;
    private final String cache;

    SignedPublisher(ObjectMapper json, Path keys, Path evidence, String cache) {
        if (!cache.matches("[a-zA-Z0-9][a-zA-Z0-9._-]{1,100}") || !keys.isAbsolute() || !evidence.isAbsolute()
                || keys.normalize().startsWith(evidence.normalize()) || evidence.normalize().startsWith(keys.normalize()))
            throw new IllegalArgumentException("Separate absolute key and evidence paths and a Trivy volume required");
        this.json = json;
        this.keys = keys;
        this.evidence = evidence;
        this.cache = cache;
    }

    String credentials(URI endpoint, UUID project) {
        try {
            return RegistryAccess.credentials(endpoint, keys.resolve(project + ".basic"));
        } catch (IOException missing) {
            throw new Failure("REGISTRY_ACCESS_DENIED", false);
        }
    }

    void attest(BuildRequestedEvent job, Path root, String image, Context context) throws IOException, InterruptedException {
        if (job.group() == null) throw new Failure("IMAGE_POLICY_REJECTED", false);
        var origin = new ImageEvidence.Origin(job.buildJobId(), job.group(), new ManifestSource(job.projectId(),
                job.sourceSnapshotId(), job.commitHash(), job.archiveChecksum(), job.sizeBytes()));
        var dest = Files.createDirectories(evidence.resolve(job.projectId().toString()));
        var output = root.resolveSibling("report.cdx");
        var metadata = root.resolveSibling("metadata.json");
        run(List.of("--entrypoint", "cat", ImageEvidence.SCANNER, "/cache/db/metadata.json"), metadata, context);
        long updated;
        try {
            updated = Instant.parse(json.readTree(metadata.toFile()).path("UpdatedAt").asText()).getEpochSecond();
        } catch (java.time.format.DateTimeParseException invalid) {
            throw new Failure("IMAGE_SCAN_STALE", false);
        }
        long now = Instant.now().getEpochSecond();
        if (updated < now - 172800 || updated > now + 60) throw new Failure("IMAGE_SCAN_STALE", false);
        run(List.of("--mount", "type=bind,source=" + root.toAbsolutePath() + ",target=/oci,readonly",
                ImageEvidence.SCANNER, "image", "--input", "/oci", "--scanners", "vuln", "--format", "cyclonedx",
                "--severity", "HIGH,CRITICAL,UNKNOWN", "--exit-code", "42", "--cache-dir", "/cache",
                "--cache-backend", "memory", "--skip-db-update", "--skip-java-db-update", "--offline-scan",
                "--disable-telemetry", "--no-progress"), output, context);
        if (Files.size(output) > 12 * 1024 * 1024) throw new Failure("IMAGE_POLICY_REJECTED", false);
        var sbom = Files.readAllBytes(output);
        try {
            ImageEvidence.requireInventory(json, sbom);
            var statement = new ImageEvidence.Statement(origin, image, "isolated", ImageEvidence.SCANNER,
                    ImageEvidence.POLICY, now, updated, ImageEvidence.hash(sbom));
            var key = KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(
                    Files.readAllBytes(keys.resolve(job.projectId() + ".pk8"))));
            var bundle = new ImageEvidence.Bundle(ImageEvidence.sign(json, statement, key), sbom);
            var temp = Files.createTempFile(dest, "proof-", ".tmp");
            try {
                json.writeValue(temp.toFile(), bundle);
                context.checkpoint();
                Files.move(temp, dest.resolve(job.buildJobId() + ".json"),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (GeneralSecurityException invalid) {
            throw new Failure("IMAGE_POLICY_REJECTED", false);
        }
    }

    private void run(List<String> args, Path output, Context context) throws IOException, InterruptedException {
        var name = "s2d-scan-" + UUID.randomUUID();
        var command = new ArrayList<>(List.of("docker", "run", "--name", name, "--rm", "--pull=never",
                "--network=none", "--read-only", "--cap-drop=ALL", "--security-opt=no-new-privileges",
                "--memory=2g", "--cpus=2", "--pids-limit=128", "--tmpfs", "/tmp:rw,noexec,size=512m",
                "--mount", "type=volume,source=" + cache + ",target=/cache,readonly"));
        command.addAll(args);
        context.checkpoint();
        var child = new ProcessBuilder(command).redirectOutput(output.toFile())
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            var deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(3);
            while (!child.waitFor(1,TimeUnit.SECONDS)) {
                context.checkpoint();
                if (System.nanoTime() > deadline || Files.size(output) > 12 * 1024 * 1024)
                    throw new Failure("IMAGE_SCAN_FAILED", true);
            }
            if (child.exitValue() == 42) throw new Failure("IMAGE_POLICY_REJECTED", false);
            if (child.exitValue() != 0) throw new Failure("IMAGE_SCAN_FAILED", true);
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly();
                new ProcessBuilder("docker", "rm", "-f", name).redirectError(ProcessBuilder.Redirect.DISCARD)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor(15,TimeUnit.SECONDS);
            }
        }
    }
}
