package com.source2deploy.buildservice.infrastructure.runner;

import com.source2deploy.buildservice.application.port.output.BuildRunner.Failure;
import com.source2deploy.event.analysis.BuildPlanMode;
import com.source2deploy.event.build.BuildRequestedEvent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

record DockerRecipe(Path context, Path dockerfile) {
    static DockerRecipe prepare(BuildRequestedEvent cmd, Path workspace) throws IOException {
        Path repo = workspace.resolve("repo");
        var plan = cmd.buildPlan();
        Path context = plan == null ? repo : repo.resolve(plan.buildContext()).normalize();
        Path app = plan == null ? repo : repo.resolve(plan.appRoot()).normalize();
        if (!context.startsWith(repo)
                || !Files.isDirectory(context)
                || !app.startsWith(context) || !Files.isDirectory(app)
                || !app.toRealPath().startsWith(repo.toRealPath())
                || !context.toRealPath().startsWith(repo.toRealPath())) {
            throw new Failure("BUILD_CONTEXT_INVALID", false);
        }
        if (plan == null || plan.mode() == BuildPlanMode.EXISTING_DOCKERFILE) {
            Path file =
                    repo.resolve(plan == null ? cmd.dockerfilePath() : plan.dockerfilePath())
                            .normalize();
            if (!file.startsWith(repo) || !Files.isRegularFile(file)
                    || !file.toRealPath().startsWith(repo.toRealPath()))
                throw new Failure("DOCKERFILE_MISSING", false);
            return new DockerRecipe(context, file);
        }
        if (!context.equals(repo.resolve(plan.appRoot()).normalize()))
            throw new Failure("BUILD_CONTEXT_INVALID", false);
        var config = plan.buildConfiguration();
        String base = config.baseImage();
        String build = config.buildCommand();
        String start = config.runCommand();
        if (!base.matches(
                        "(node:[0-9.]+-alpine|python:[0-9.]+-slim|eclipse-temurin:[0-9]+-jre-alpine)")
                || !build.matches("[a-zA-Z0-9 ._=/&-]+")
                || !start.matches("[a-zA-Z0-9 ._:/=*-]+")
                || !config.buildArgs().keySet().stream()
                        .allMatch(
                                Set.of(
                                                "JAVA_VERSION",
                                                "NODE_VERSION",
                                                "PYTHON_VERSION",
                                                "PACKAGE_MANAGER")
                                        ::contains)
                || config.buildArgs().values().stream()
                        .anyMatch(v -> !v.matches("[a-zA-Z0-9._-]+"))) {
            throw new Failure("BUILD_CONFIG_UNSUPPORTED", false);
        }
        StringBuilder spec = new StringBuilder();
        if (base.startsWith("eclipse-temurin:")) {
            boolean gradle = "gradle".equals(cmd.buildTool());
            String version = base.split("[:-]")[2];
            String builder =
                    gradle
                            ? "gradle:8-jdk" + version
                            : "maven:3.9.9-eclipse-temurin-" + version + "-alpine";
            String artifact = gradle ? "build/libs" : "target";
            if (!Set.of(
                                    "mvn -B -DskipTests package",
                                    "./mvnw -B -DskipTests package",
                                    "gradle bootJar -x test",
                                    "./gradlew bootJar -x test")
                            .contains(build)
                    || !start.equals("java -jar " + artifact + "/*.jar"))
                throw new Failure("JAVA_CONFIG_INVALID", false);
            spec.append("FROM ").append(builder).append(" AS compile\nWORKDIR /src\nCOPY . .\n");
            if (build.startsWith("./"))
                spec.append("RUN chmod +x ").append(build.split(" ")[0]).append("\n");
            spec.append("RUN ")
                    .append(build)
                    .append("\nRUN set -eu; set -- $(find ")
                    .append(artifact)
                    .append(
                            " -maxdepth 1 -name '*.jar' ! -name '*-plain.jar' ! -name"
                                    + " '*-sources.jar' ! -name '*-javadoc.jar'); ")
                    .append("test \"$#\" -eq 1; cp \"$1\" /tmp/app.jar\n")
                    .append("FROM ")
                    .append(base)
                    .append("\nWORKDIR /app\nCOPY --from=compile /tmp/app.jar app.jar\n");
            start = "java -jar app.jar";
        } else {
            if (base.startsWith("node:")) {
                String lock =
                        build.startsWith("npm ci")
                                ? "package-lock.json"
                                : build.contains("pnpm install") ? "pnpm-lock.yaml" : "yarn.lock";
                if (!Files.isRegularFile(context.resolve(lock)))
                    throw new Failure("NODE_LOCKFILE_MISSING", false);
            }
            spec.append("FROM ")
                    .append(base)
                    .append("\nWORKDIR /app\nCOPY . .\nRUN ")
                    .append(build)
                    .append("\n");
        }
        spec.append("EXPOSE ").append(plan.targetPort()).append("\nCMD [\"");
        spec.append(String.join("\",\"", start.trim().split(" +"))).append("\"]\n");
        return new DockerRecipe(
                context, Files.writeString(workspace.resolve("Dockerfile.generated"), spec));
    }
}
