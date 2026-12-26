package com.source2deploy.fixtures;

import com.source2deploy.sourceservice.SourceServiceApplication;
import com.source2deploy.sourceservice.application.port.output.GitFetchPort;

import org.springframework.boot.SpringApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import java.io.*;
import java.nio.file.Files;

/** Test-only entry point. All storage, outbox and Kafka paths use the application beans. */
@Configuration
public class PipelineSource {
    public static void main(String[] args) {
        new SpringApplication(SourceServiceApplication.class, PipelineSource.class).run(args);
    }

    @Bean
    @Primary
    GitFetchPort fixtureCheckout() {
        return (url, branch, hash, token, dir) -> {
            try {
                Files.createDirectories(dir);
                if ("self-build".equals(branch)) {
                    String commit = "b13809d0c855216deb7d34d954a85f6a79651d1c";
                    var archive = Files.createTempFile("self-build-", ".zip");
                    try {
                        var git = new ProcessBuilder("git", "-C", "..", "archive", "--format=zip",
                                "-o", archive.toString(), commit).inheritIO().start();
                        if (git.waitFor() != 0) throw new IOException("Git archive failed");
                        try (var zip = new java.util.zip.ZipInputStream(Files.newInputStream(archive))) {
                            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                                var target = dir.resolve(entry.getName()).normalize();
                                if (!target.startsWith(dir)) throw new IOException("Invalid Git path");
                                if (entry.isDirectory()) Files.createDirectories(target);
                                else {
                                    Files.createDirectories(target.getParent());
                                    Files.copy(zip, target);
                                }
                            }
                        }
                        return commit;
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new IOException(ex);
                    } finally {
                        Files.deleteIfExists(archive);
                    }
                }
                if ("e2e-rollout".equals(branch)) {
                    var rootfsDir = System.getenv("S2D_E2E_ROOTFS_DIR");
                    if (rootfsDir == null || rootfsDir.isBlank())
                        throw new IllegalStateException("S2D_E2E_ROOTFS_DIR is required for e2e-rollout");
                    var rootfs = java.nio.file.Path.of(rootfsDir);
                    Files.copy(rootfs.resolve("busybox"), Files.createDirectories(dir.resolve("bin")).resolve("busybox"));
                    Files.copy(rootfs.resolve("ld-musl-x86_64.so.1"),
                            Files.createDirectories(dir.resolve("lib")).resolve("ld-musl-x86_64.so.1"));
                    Files.writeString(dir.resolve("package.json"), "{\"name\":\"s2d-e2e-app\",\"version\":\"1.0.0\"}\n");
                    var workerDir = Files.createDirectories(dir.resolve("worker"));
                    Files.writeString(workerDir.resolve("serve.sh"), """
                            #!/bin/sh
                            while IFS= read -r line; do
                              line="${line%$(printf '\\r')}"
                              [ -z "$line" ] && break
                            done
                            body="worker-ok"
                            printf 'HTTP/1.1 200 OK\\r\\nContent-Type: text/plain\\r\\nContent-Length: %d\\r\\nConnection: close\\r\\n\\r\\n%s' "${#body}" "$body"
                            """);
                    Files.writeString(workerDir.resolve("Dockerfile"), """
                            FROM scratch
                            COPY --chmod=0755 bin/busybox /bin/busybox
                            COPY --chmod=0755 bin/busybox /bin/sh
                            COPY --chmod=0755 bin/busybox /bin/wget
                            COPY --chmod=0755 bin/busybox /bin/nc
                            COPY --chmod=0755 bin/busybox /bin/printf
                            COPY --chmod=0755 bin/busybox /bin/cat
                            COPY --chmod=0755 lib/ld-musl-x86_64.so.1 /lib/ld-musl-x86_64.so.1
                            COPY --chmod=0755 lib/ld-musl-x86_64.so.1 /lib/libc.musl-x86_64.so.1
                            COPY package.json /app/node_modules/s2d-e2e-worker/package.json
                            COPY --chmod=0755 worker/serve.sh /bin/serve.sh
                            EXPOSE 8080
                            CMD ["/bin/busybox", "nc", "-lk", "-p", "8080", "-e", "/bin/serve.sh"]
                            """);
                    var apiDir = Files.createDirectories(dir.resolve("api"));
                    Files.writeString(apiDir.resolve("serve.sh"), """
                            #!/bin/sh
                            while IFS= read -r line; do
                              line="${line%$(printf '\\r')}"
                              [ -z "$line" ] && break
                            done
                            secret="missing"
                            if [ "$(cat /run/secrets/TOKEN/value 2>/dev/null)" = "e2e-vault-token" ]; then
                              secret="ok"
                            fi
                            peer="$(wget -qO- http://worker:8080/ 2>/dev/null || echo peer-fail)"
                            body="api-ok|secret=${secret}|peer=${peer}"
                            printf 'HTTP/1.1 200 OK\\r\\nContent-Type: text/plain\\r\\nContent-Length: %d\\r\\nConnection: close\\r\\n\\r\\n%s' "${#body}" "$body"
                            """);
                    Files.writeString(apiDir.resolve("Dockerfile"), """
                            FROM scratch
                            COPY --chmod=0755 bin/busybox /bin/busybox
                            COPY --chmod=0755 bin/busybox /bin/sh
                            COPY --chmod=0755 bin/busybox /bin/wget
                            COPY --chmod=0755 bin/busybox /bin/nc
                            COPY --chmod=0755 bin/busybox /bin/printf
                            COPY --chmod=0755 bin/busybox /bin/cat
                            COPY --chmod=0755 lib/ld-musl-x86_64.so.1 /lib/ld-musl-x86_64.so.1
                            COPY --chmod=0755 lib/ld-musl-x86_64.so.1 /lib/libc.musl-x86_64.so.1
                            COPY package.json /app/node_modules/s2d-e2e-api/package.json
                            COPY --chmod=0755 api/serve.sh /bin/serve.sh
                            EXPOSE 8080
                            CMD ["/bin/busybox", "nc", "-lk", "-p", "8080", "-e", "/bin/serve.sh"]
                            """);
                    Files.writeString(dir.resolve("compose.yml"), """
                            services:
                              worker:
                                build:
                                  context: .
                                  dockerfile: worker/Dockerfile
                              api:
                                build:
                                  context: .
                                  dockerfile: api/Dockerfile
                                ports:
                                  - "8080:8080"
                                depends_on:
                                  worker:
                                    condition: service_healthy
                            """);
                    return "e".repeat(40);
                }
                if ("incremental".equals(branch)) {
                    if (!"a".repeat(40).equals(hash) && !"b".repeat(40).equals(hash))
                        throw new IllegalArgumentException("Expected fixture commit");
                    Files.writeString(Files.createDirectories(dir.resolve("suite/shared")).resolve("value.txt"),hash);
                    var compose = new StringBuilder("services:\n");
                    for (int i=1; i<=4; i++) {
                        String name = "app-"+i;
                        boolean shared = i<=2;
                        String root = shared ? "suite" : name;
                        var app = Files.createDirectories(dir.resolve(shared ? "suite/"+name : name));
                        Files.writeString(app.resolve("Dockerfile"),"FROM python:3.12-alpine\n"
                                + (shared ? "COPY shared/value.txt /value.txt\n" : "")
                                + (i==3 ? "ARG S2D_IMAGE_BASE\nLABEL base=$S2D_IMAGE_BASE\n" : "")
                                + "LABEL app="+name+"\nEXPOSE 8080\nCMD [\"python\",\"-m\",\"http.server\",\"8080\"]\n");
                        compose.append("  ").append(name).append(":\n    build: {context: ").append(root)
                                .append(", dockerfile: ").append(shared ? name+"/" : "").append("Dockerfile}\n");
                    }
                    Files.writeString(dir.resolve("compose.yml"),compose);
                    return hash;
                }
                if ("release-group".equals(branch)) {
                    Files.writeString(dir.resolve("common.txt"), "shared by each build " + System.getenv().getOrDefault("S2D_FIXTURE_RUN", ""));
                    Files.writeString(dir.resolve(".env"), "PASSWORD=s2d-private-canary");
                    Files.writeString(Files.createDirectories(dir.resolve("nested")).resolve(".ENV.production"),
                            "PASSWORD=s2d-private-canary");
                    Files.writeString(dir.resolve("nested/identity.pem"), "s2d-private-canary");
                    var compose = new StringBuilder("services:\n");
                    for (int i = 1; i <= 10; i++) {
                        String key = "app-" + i;
                        Files.writeString(Files.createDirectories(dir.resolve(key)).resolve("Dockerfile"),
                                "FROM python:3.12-alpine\nCOPY common.txt /common.txt\n"
                                        + (i == 3 ? "ARG S2D_IMAGE_BASE\nRUN echo \"$S2D_IMAGE_BASE\" | "
                                                + "grep -Eq '/app-1@sha256:[a-f0-9]{64}$'\nLABEL base=$S2D_IMAGE_BASE\n" : "")
                                        + "RUN --mount=type=bind,target=/fixture test ! -e /fixture/.env"
                                        + " && test ! -e /fixture/nested/.ENV.production && test ! -e /fixture/nested/identity.pem\n"
                                        + (switch (i) {
                                            case 4 -> "RUN echo s2d-output-canary && exit 19\n";
                                            case 7 -> "ARG S2D_IMAGE_BASE\nLABEL base=$S2D_IMAGE_BASE\n";
                                            case 5, 8, 9 -> "RUN sleep " + (i == 5 ? 45 : 10) + "\n";
                                            default -> "";
                                        })
                                        + "LABEL app=" + key
                                        + "\nRUN sleep 2\nEXPOSE 8080\n"
                                        + "RUN mkdir /www && echo " + key + " > /www/index.html\n"
                                        + "CMD [\"python\",\"-m\",\"http.server\",\"8080\",\"--directory\",\"/www\"]\n");
                        compose.append("  ").append(key).append(":\n    build: {context: ., dockerfile: ")
                                .append(key).append("/Dockerfile}\n");
                    }
                    Files.writeString(dir.resolve("compose.yml"), compose);
                } else if ("no-app".equals(branch)) {
                    Files.writeString(dir.resolve("README.md"), "no application");
                } else if ("node".equals(branch)) {
                    Files.writeString(
                            dir.resolve("package.json"),
                            "{\"name\":\"fixture\",\"version\":\"1.0.0\",\"scripts\":{\"start\":\"node"
                                + " app.js\"},\"engines\":{\"node\":\"22\"}}");
                    Files.writeString(
                            dir.resolve("package-lock.json"),
                            "{\"name\":\"fixture\",\"version\":\"1.0.0\",\"lockfileVersion\":3,\"packages\":{}}");
                    Files.writeString(
                            dir.resolve("app.js"),
                            "require('http').createServer((req,res)=>res.end('s2d-ready')).listen(8080)");
                } else {
                    String step =
                            switch (branch) {
                                case "bad" -> "RUN exit 19\n";
                                case "cancel" -> "RUN sleep 40\n";
                                default -> "";
                            };
                    Files.writeString(
                            dir.resolve("Dockerfile"),
                            "FROM python:3.12-alpine\n"
                                    + step
                                    + "COPY index.html .\n"
                                    + "EXPOSE 8080\n"
                                    + "CMD [\"python\",\"-m\",\"http.server\",\"8080\"]\n");
                    Files.writeString(dir.resolve("index.html"), "s2d-ready");
                }
                return "a".repeat(40);
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        };
    }
}
