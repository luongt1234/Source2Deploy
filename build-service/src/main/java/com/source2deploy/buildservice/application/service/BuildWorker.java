package com.source2deploy.buildservice.application.service;

import com.source2deploy.buildservice.application.port.output.BuildRunner;
import com.source2deploy.buildservice.application.port.output.BuildWorkStore;
import com.source2deploy.buildservice.domain.model.BuildValidation;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class BuildWorker {
    private final BuildWorkStore queue;
    private final BuildRunner runner;
    private final int attempts;

    public BuildWorker(
            BuildWorkStore queue, BuildRunner runner, @Value("${build.attempts:3}") int attempts) {
        this.queue = queue;
        this.runner = runner;
        this.attempts = attempts;
    }

    @Scheduled(fixedDelayString = "${build.poll-ms:500}", scheduler = "buildScheduler")
    public void runNext() {
        var claim = queue.claim(runner.mode());
        if (claim == null) return;
        String error = BuildValidation.error(claim.request(), !"simulated".equals(runner.mode()));
        boolean retry = false;
        BuildRunner.Image result = null;
        if (claim.attempt() > attempts) error = "BUILD_RETRIES_EXHAUSTED";
        if (error == null && queue.renew(claim)) {
            try {
                result = execute(claim);
            } catch (BuildRunner.Failure failure) {
                error = failure.getMessage();
                retry = failure.retryable;
            } catch (RuntimeException unexpected) {
                LoggerFactory.getLogger(getClass())
                        .error(
                                "Build {} failed with {}",
                                claim.id(),
                                unexpected.getClass().getSimpleName());
                error = "BUILD_INTERNAL_ERROR";
                retry = true;
            }
        }
        if (result == null && error == null) error = "BUILD_INTERRUPTED";
        queue.finish(claim, result, error, retry && claim.attempt() < attempts);
    }

    private BuildRunner.Image execute(BuildWorkStore.Claim claim) {
        // Renew even while a registry or S3 request is blocked, without a DB write per archive
        // entry.
        var active = new AtomicBoolean(true);
        var context =
                new BuildRunner.Context() {
                    private BuildRunner.Intent intent = claim.intent();

                    public boolean active() {
                        return active.get() && !Thread.currentThread().isInterrupted();
                    }

                    public void log(String step) {
                        queue.log(claim, step);
                    }

                    public BuildRunner.Intent intent() {
                        return intent;
                    }

                    public void beforePush(BuildRunner.Intent intent) {
                        queue.beforePush(claim, intent);
                        this.intent = intent;
                    }
                };
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var execution = pool.submit(() -> runner.run(claim.request(), context));
            try {
                while (true) {
                    try {
                        return execution.get(1, TimeUnit.SECONDS);
                    } catch (TimeoutException pending) {
                        if (!queue.renew(claim))
                            throw new BuildRunner.Failure("BUILD_INTERRUPTED", false);
                    }
                }
            } catch (ExecutionException error) {
                if (error.getCause() instanceof BuildRunner.Failure failure) throw failure;
                throw new IllegalStateException(error.getCause());
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new BuildRunner.Failure("BUILD_INTERRUPTED", true);
            } finally {
                active.set(false);
                execution.cancel(true);
            }
        }
    }
}
