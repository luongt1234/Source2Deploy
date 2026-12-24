package com.source2deploy.infrastructureservice.sandbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

@Component
@ConditionalOnProperty(name = "release.sandbox.enabled", havingValue = "true")
class DockerCli {
    private final ObjectMapper json;

    DockerCli(ObjectMapper json) {
        this.json = json;
    }

    JsonNode inspect(String kind, String name) {
        var output = execute(List.of(kind, "inspect", name), true);
        if (output == null) return null;
        try {
            return json.readTree(output).required(0);
        } catch (IOException | IllegalArgumentException invalid) {
            throw new SandboxUnavailable();
        }
    }

    String run(String... args) {
        return execute(List.of(args), false);
    }

    // Secret bytes travel over stdin only. No command arguments, environment variables or captured process output.
    void supply(byte[] value, String... args) {
        var command = Stream.concat(Stream.of("docker"),Stream.of(args)).toList();
        Process child = null;
        try {
            var process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            child = process;
            var write = new FutureTask<>(() -> {
                try (var input = process.getOutputStream()) { input.write(value); }
                return true;
            });
            Thread.startVirtualThread(write);
            write.get(10,TimeUnit.SECONDS);
            if (!process.waitFor(15,TimeUnit.SECONDS)) throw new SandboxUnavailable();
            if (process.exitValue()!=0) throw VaultSecrets.denied();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new SandboxUnavailable();
        } catch (IOException | java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failed) {
            throw new SandboxUnavailable();
        } finally {
            if (child != null && child.isAlive()) child.destroyForcibly();
        }
    }

    private String execute(List<String> args, boolean inspect) {
        Process process = null;
        try {
            var command = Stream.concat(Stream.of("docker"), args.stream()).toList();
            var child = new ProcessBuilder(command).redirectErrorStream(true).start();
            process = child;
            child.getOutputStream().close();
            var output = new FutureTask<>(() -> new String(child.getInputStream().readNBytes(1_048_576),
                    StandardCharsets.UTF_8).trim());
            Thread.startVirtualThread(output);
            if (!child.waitFor(30, TimeUnit.SECONDS)) throw new SandboxUnavailable();
            var text = output.get(2, TimeUnit.SECONDS);
            if (child.exitValue() == 0) return text;
            if (inspect && (text.toLowerCase(java.util.Locale.ROOT).contains("no such " + args.getFirst())
                    || text.contains("network " + args.getLast() + " not found"))) return null;
            throw new SandboxUnavailable();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new SandboxUnavailable();
        } catch (IOException | java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failed) {
            throw new SandboxUnavailable();
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
        }
    }
}
