package com.source2deploy.buildservice;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;

import org.springframework.jdbc.core.JdbcTemplate;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

record PublicationRecovery(JdbcTemplate db, Path tmp, ProcessBuilder template, List<Process> processes) {
    private Process start(String phase) throws Exception {
        var args = new ArrayList<>(template.command());
        if (!phase.equals("relay")) {
            String jar = args.removeLast();
            assertEquals("-jar", args.removeLast());
            args.addAll(List.of("-Dloader.path=" + Path.of("target/test-classes").toAbsolutePath(),
                    "-Dloader.main=com.source2deploy.fixtures.PublicationWorker",
                    "-Dfixture.phase=" + phase, "-Dfixture.marker=" + tmp.resolve(phase),
                    "-Dbuild.outbox-ms=3600000", "-cp", jar, "org.springframework.boot.loader.launch.PropertiesLauncher"));
        }
        var builder = new ProcessBuilder(args).redirectErrorStream(true).redirectOutput(
                template.redirectOutput().file().toPath().resolveSibling(phase + ".log").toFile());
        builder.environment().putAll(template.environment());
        var process = builder.start();
        processes.add(process);
        return process;
    }

    private static void crash(Process process) throws Exception {
        assertTrue(process.isAlive());
        process.destroyForcibly();
        assertTrue(process.waitFor(15, TimeUnit.SECONDS));
    }

    void exercise(UUID group) throws Exception {
        String digest = null;
        for (var phase : List.of("intent", "verified")) {
            var process = start(phase);
            var marker = tmp.resolve(phase);
            await().atMost(Duration.ofSeconds(150)).until(() -> Files.exists(marker) && Files.size(marker) == 71);
            crash(process);
            String stored = db.queryForObject("select push_digest from build_jobs where status='BUILDING'", String.class);
            assertEquals(stored, Files.readString(marker));
            if (digest != null) assertEquals(digest, stored);
            digest = stored;
            assertEquals(0, db.queryForObject("select count(*) from build_outbox", Integer.class));
        }
        // Two independent workers contend for the expired lease, both with a delayed relay.
        var a = start("claim-a");
        var b = start("claim-b");
        await().atMost(Duration.ofSeconds(150)).until(() -> db.queryForObject("""
                select count(*) from build_outbox where published_at is null and topic='group.build.events'
                """, Integer.class) == 1);
        crash(a);
        crash(b);
        assertEquals(3, db.queryForObject("select attempt from build_jobs", Integer.class));
        assertEquals(digest, db.queryForObject("select image_digest from container_images", String.class));
        assertEquals("BUILDING", db.queryForObject("select status from it_deployment.release_groups where id=?",
                String.class, group));
        start("relay");
        await().atMost(Duration.ofSeconds(100)).until(() -> "BUILD_SUCCEEDED".equals(db.queryForObject(
                "select status from it_deployment.release_groups where id=?", String.class, group)));
        assertEquals(1, db.queryForObject("""
                select count(*) from build_outbox o join it_deployment.deployment_inbox_events i on i.event_id=o.event_id
                where o.published_at is not null and i.outcome='APPLIED' and o.topic='group.build.events'
                """, Integer.class));
        System.out.println("Publication recovery verified persisted intent, registry acknowledgement and outbox replay");
    }
}
