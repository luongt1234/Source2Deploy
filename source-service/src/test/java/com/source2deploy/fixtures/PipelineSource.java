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
