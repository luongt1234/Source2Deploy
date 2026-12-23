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
                if ("release-group".equals(branch)) {
                    Files.writeString(dir.resolve("common.txt"), "shared by each build");
                    var compose = new StringBuilder("services:\n");
                    for (int i = 1; i <= 10; i++) {
                        String key = "app-" + i;
                        Files.writeString(Files.createDirectories(dir.resolve(key)).resolve("Dockerfile"),
                                "FROM python:3.12-alpine\nCOPY common.txt /common.txt\n"
                                        + (i == 3 ? "ARG S2D_IMAGE_BASE\nRUN echo \"$S2D_IMAGE_BASE\" | "
                                                + "grep -Eq '/app-1@sha256:[a-f0-9]{64}$'\nLABEL base=$S2D_IMAGE_BASE\n" : "")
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
