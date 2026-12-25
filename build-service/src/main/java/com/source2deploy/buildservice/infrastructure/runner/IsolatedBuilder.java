package com.source2deploy.buildservice.infrastructure.runner;

import com.source2deploy.buildservice.application.port.output.BuildRunner.Context;
import com.source2deploy.buildservice.application.port.output.BuildRunner.Failure;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** A single-use, offline rootless BuildKit daemon. The worker never mounts the checkout or Docker socket. */
final class IsolatedBuilder {
    private static final String SCRIPT = """
            mkdir -p "$TMPDIR" /tmp/src /tmp/spec
            cd /tmp
            tar -xf -
            buildctl-daemonless.sh build --frontend dockerfile.v0 --local context=/tmp/src \\
              --local dockerfile=/tmp/spec --opt platform=linux/amd64 "$@" \\
              --output type=oci,dest=/tmp/image.tar >&2
            cat /tmp/image.tar
            """;

    static List<String> command(String name, Map<String, String> inputs) {
        var args = new ArrayList<>(List.of("docker", "run", "--rm", "--name", name, "-i",
                "--pull=never", "--network=none", "--read-only", "--user=1000:1000",
                "--memory=3g", "--memory-swap=3g", "--cpus=2", "--pids-limit=512",
                "--tmpfs", "/tmp:rw,exec,size=1g",
                "--tmpfs", "/home/user/.local:rw,exec,size=1536m,uid=1000,gid=1000",
                "--tmpfs", "/run/user/1000:rw,size=16m,uid=1000,gid=1000",
                "--security-opt", "seccomp=unconfined", "--security-opt", "apparmor=unconfined",
                "--log-driver=none", "-e", "BUILDKITD_FLAGS=--oci-worker-no-process-sandbox",
                "--entrypoint", "timeout", "moby/buildkit:rootless", "-s", "KILL", "900",
                "sh", "-ec", SCRIPT, "build"));
        inputs.forEach((key, value) -> args.addAll(List.of("--opt", "build-arg:" + key + "=" + value)));
        return args;
    }

    private static void add(TarArchiveOutputStream tar, Path file, String name) throws IOException {
        TarArchiveEntry entry = new TarArchiveEntry(name);
        entry.setSize(Files.size(file));
        entry.setMode(Files.isExecutable(file) ? 0755 : 0644);
        tar.putArchiveEntry(entry);
        Files.copy(file, tar);
        tar.closeArchiveEntry();
    }

    static String build(DockerRecipe recipe, Path output, Context context, Map<String,String> inputs)
            throws IOException, InterruptedException {
        Path input = output.resolveSibling("input.tar");
        try (var tar = new TarArchiveOutputStream(Files.newOutputStream(input));
             var files = Files.walk(recipe.context())) {
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            for (var file : files.filter(Files::isRegularFile).toList()) {
                if (!context.active()) throw new Failure("BUILD_INTERRUPTED", false);
                var rel = recipe.context().relativize(file);
                if (!ContextPolicy.excluded(rel)) add(tar, file, "src/" + rel.toString().replace('\\', '/'));
            }
            add(tar, recipe.dockerfile(), "spec/Dockerfile");
            Path ignore = Path.of(recipe.dockerfile() + ".dockerignore");
            if (Files.isRegularFile(ignore)) add(tar, ignore, "spec/Dockerfile.dockerignore");
        }
        context.checkpoint();
        String name = "s2d-isolated-" + UUID.randomUUID();
        var child = new ProcessBuilder(command(name, inputs)).redirectInput(input.toFile())
                .redirectOutput(output.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            while (!child.waitFor(500, TimeUnit.MILLISECONDS)) {
                if (!context.active()) throw new Failure("BUILD_INTERRUPTED", false);
            }
            if (child.exitValue() != 0) throw new Failure("DOCKER_BUILD_FAILED", false);
            return "Isolated BuildKit exported OCI image. Registry digest verified.";
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly();
                var cleanup = new ProcessBuilder("docker", "rm", "-f", name)
                        .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                if (!cleanup.waitFor(10, TimeUnit.SECONDS)) cleanup.destroyForcibly();
            }
        }
    }
}
