package com.source2deploy.buildservice;

import static com.source2deploy.buildservice.PipelineEnvironment.*;
import static com.source2deploy.buildservice.RegistryImageVerifier.docker;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import java.net.*;
import java.net.http.*;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import com.source2deploy.event.DomainEvent;
import com.source2deploy.event.KafkaTopics;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;

record ReleaseGroupScenarios(JdbcTemplate db, KafkaTemplate<String, Object> kafka, RegistryImageVerifier images) {
    void recovery(HttpClient client, String host, ProcessBuilder worker, List<Process> processes)
            throws Exception {
        Process first = worker.start();
        processes.add(first);
        var restart = approveGroup(client, host, List.of("app-8"), Map.of());
        UUID job = runningJob(restart.id());
        assertTrue(first.isAlive());
        var descendants = first.descendants().toList();
        first.destroyForcibly();
        assertTrue(first.waitFor(15, TimeUnit.SECONDS));
        descendants.forEach(p -> { if (p.isAlive()) p.destroyForcibly(); });
        var replacement = worker.redirectOutput(worker.redirectOutput().file().toPath()
                .resolveSibling("worker-restarted.log").toFile()).start();
        processes.add(replacement);
        expectGroup(restart.id(), "BUILD_SUCCEEDED");
        assertTrue(replacement.isAlive());
        assertEquals(2, db.queryForObject("select attempt from build_jobs where id=?", Integer.class, job));
        assertEquals(1, db.queryForObject("select count(*) from build_outbox where job_id=? and topic='group.build.events'",
                Integer.class, job));
        System.out.println("Recovery restarted worker reclaimed " + job);

        var failed = approveGroup(client, host, List.of("app-4", "app-2", "app-1"),
                Map.of("app-2", Map.of("imageInputs", Map.of("S2D_IMAGE_BASE", "app-4"))));
        expectGroup(failed.id(), "BUILD_FAILED");
        var sibling = child(failed.id(), "app-1");
        assertNotNull(sibling.get("image_digest"));
        assertEquals("BLOCKED", child(failed.id(), "app-2").get("status"));
        var old = child(failed.id(), "app-4");
        assertEquals("DOCKER_BUILD_FAILED", old.get("error_code"));
        var retry = groupRequest(failed.url() + "/services/app-4/retry", "retry-4", "");
        for (int i = 0; i < 2; i++)
            assertEquals(202, client.send(retry, HttpResponse.BodyHandlers.discarding()).statusCode());
        expectGroup(failed.id(), "BUILD_FAILED");
        assertEquals(sibling, child(failed.id(), "app-1"));
        assertNotEquals(old.get("build_job_id"), child(failed.id(), "app-4").get("build_job_id"));
        assertEquals(2, db.queryForObject("select count(distinct stage_execution_id) from it_deployment.release_build_attempts where deployment_id=?",
                Integer.class, old.get("id")));
        // A deterministic Dockerfile error must fail again on the same approved snapshot.
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
        var event = mapper.readValue(db.queryForObject(
                "select envelope::text from build_outbox where job_id=? and topic='group.build.events'",
                String.class, old.get("build_job_id")), DomainEvent.class);
        var stale = DomainEvent.of(event.eventType(), event.aggregateId(), event.correlationId(), event.payload());
        for (var replay : List.of(event, event, stale))
            kafka.send(KafkaTopics.GROUP_BUILD_EVENTS, event.aggregateId().toString(), replay).get(20, TimeUnit.SECONDS);
        await().atMost(Duration.ofSeconds(30)).until(() -> db.queryForObject("""
                select count(*) from it_deployment.deployment_inbox_events where event_id=? and outcome='IGNORED'
                """, Integer.class, stale.eventId()) == 1);
        assertEquals(1, db.queryForObject("select count(*) from it_deployment.deployment_inbox_events where event_id=?",
                Integer.class, event.eventId()));
        System.out.println("Recovery retry kept sibling digest and rejected replay");

        var cancel = approveGroup(client, host, List.of("app-5"), Map.of());
        UUID cancelled = runningJob(cancel.id());
        assertEquals(202, client.send(groupRequest(cancel.url() + "/cancel", "cancel-group", ""),
                HttpResponse.BodyHandlers.discarding()).statusCode());
        expectGroup(cancel.id(), "CANCELLED");
        assertEquals("CANCELLED", db.queryForObject("select status from build_jobs where id=?", String.class, cancelled));

        var timeout = approveGroup(client, host, List.of("app-9", "app-7"),
                Map.of("app-7", Map.of("imageInputs", Map.of("S2D_IMAGE_BASE", "app-9"))));
        UUID late = runningJob(timeout.id());
        db.update("update it_deployment.release_build_attempts set deadline_at=now()-interval '1 second' where job_id=?", late);
        expectGroup(timeout.id(), "BUILD_FAILED");
        await().atMost(Duration.ofSeconds(100)).until(() -> db.queryForObject("""
                select count(*) from build_outbox o join it_deployment.deployment_inbox_events i on i.event_id=o.event_id
                where o.job_id=? and i.outcome='IGNORED' and i.event_type='BuildCompletedEvent'
                """, Integer.class, late) == 1);
        assertEquals("BUILD_TIMEOUT", child(timeout.id(), "app-9").get("error_code"));
        assertNull(child(timeout.id(), "app-9").get("image_digest"));
        assertEquals("BLOCKED", child(timeout.id(), "app-7").get("status"));
        assertEquals(202, client.send(groupRequest(timeout.url() + "/services/app-9/retry", "retry-9", ""),
                HttpResponse.BodyHandlers.discarding()).statusCode());
        expectGroup(timeout.id(), "BUILD_SUCCEEDED");
        assertNotEquals(late, child(timeout.id(), "app-9").get("build_job_id"));
        var unblocked = (UUID) child(timeout.id(), "app-7").get("build_job_id");
        assertNotNull(unblocked);
        var producer = child(timeout.id(), "app-9");
        String repository = db.queryForObject("select repository_name from container_images where build_job_id=?",
                String.class, producer.get("build_job_id"));
        runRecoveredImage(unblocked, repository + "@" + producer.get("image_digest"));
        System.out.println("Recovery retry after timeout unblocked dependent and verified HTTP");
        assertEquals(0, db.queryForObject("""
                select count(*) from it_deployment.deployment_outbox_events
                where topic in ('infrastructure.events','group.infrastructure.events')
                """, Integer.class));
        assertEquals(0, db.queryForObject("""
                select count(*) from (
                    select build_logs as data from build_jobs union all select envelope::text from build_outbox
                    union all select payload from it_deployment.deployment_outbox_events
                    union all select message from it_monitoring.deployment_logs
                ) logs where data like '%s2d-private-canary%' or data like '%s2d-output-canary%'
                """, Integer.class));
        System.out.println("Recovery cancellation, timeout, late success and redaction verified");
    }

    private void runRecoveredImage(UUID id, String expectedInput) throws Exception {
        var image = db.queryForMap("select repository_name, image_digest from container_images where build_job_id=?", id);
        String ref = "s2d-canary:" + id;
        images.importVerified((String) image.get("repository_name"), (String) image.get("image_digest"), ref);
        try {
            assertEquals(expectedInput, docker("image", "inspect", "--format", "{{.Config.Labels.base}}", ref).trim());
            assertEquals("", docker("run", "--rm", "--network=none", "--entrypoint", "sh", ref,
                    "-c", "test ! -e /fixture/.env && ! grep -r -l s2d-private-canary /www /common.txt").trim());
        } finally {
            docker("image", "rm", ref);
        }
        images.checkHttp(id, (String) image.get("repository_name"), (String) image.get("image_digest"), "app-7");
    }

    private Map<String,Object> child(UUID group, String key) {
        return db.queryForMap("""
                select id,status,build_job_id,image_digest,error_code from it_deployment.deployments
                where release_group_id=? and service_key=?
                """, group, key);
    }

    private UUID runningJob(UUID group) {
        return await().atMost(Duration.ofSeconds(110)).until(() -> db.queryForList("""
                select j.id from build_jobs j join it_deployment.deployments d on d.build_job_id=j.id
                where d.release_group_id=? and j.status='BUILDING' and j.build_logs like '%BUILDING_IMAGE%'
                """, UUID.class, group).stream().findFirst().orElse(null), Objects::nonNull);
    }

    private void expectGroup(UUID group, String expected) {
        await().atMost(Duration.ofSeconds(150)).until(() -> expected.equals(db.queryForObject(
                "select status from it_deployment.release_groups where id=?", String.class, group)));
    }

    record Group(UUID id, String url, HttpRequest get, com.fasterxml.jackson.databind.JsonNode draft) {}

    Group approveGroup(HttpClient client, String host, List<String> selected,
                               Map<String, ?> overrides) throws Exception {
        return approveGroup(client,host,selected,overrides,"group-"+selected.getFirst(),null,null);
    }

    private Group approveGroup(HttpClient client, String host, List<String> selected, Map<String,?> overrides,
                               String key, String commit, UUID baseline) throws Exception {
        int count = selected.size();
        UUID project = GROUP_PROJECT;
        String repo = "https://github.com/example/fixture.git";
        String url = host + "/api/v1/release-groups";
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        var source = new HashMap<String,Object>(Map.of("projectId", project,
                "branch", commit!=null ? "incremental" : SELF ? "self-build" : "release-group",
                "repositoryUrl", repo, "environment", "dev"));
        if (commit!=null) source.put("commitHash",commit);
        var create = json.writeValueAsString(source);
        var request = groupRequest(url, "create-" + key, create);
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(202, response.statusCode(), response.body());
        var group = UUID.fromString(json.readTree(response.body()).at("/data/id").asText());
        var replay = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(202, replay.statusCode(), replay.body());
        assertEquals(group.toString(), json.readTree(replay.body()).at("/data/id").asText());
        UUID coordinator = db.queryForObject(
                "select coordinator_id from it_deployment.release_groups where id=?", UUID.class, group);
        await().atMost(Duration.ofSeconds(60)).until(() -> db.queryForObject(
                "select status from it_deployment.release_groups where id=?", String.class, group)
                .matches("AWAITING_APPROVAL|FAILED"));
        var get = HttpRequest.newBuilder(URI.create(url + "/" + group))
                .header("X-S2D-Gateway-Key", "e".repeat(64)).header("X-S2D-User-Subject", "fixture").build();
        var draft = json.readTree(client.send(get, HttpResponse.BodyHandlers.ofString()).body()).required("data");
        assertEquals("AWAITING_APPROVAL", draft.path("status").asText(), draft.toString());
        assertEquals(commit==null ? 10 : 4, draft.at("/proposal/draft/services").size());
        assertEquals(0, draft.path("children").size());
        assertEquals(0, db.queryForObject("select count(*) from build_jobs where deployment_id=?", Integer.class, coordinator));
        assertEquals(1, db.queryForObject("select count(*) from it_source.sources where deployment_id=?", Integer.class, coordinator));
        var body = new HashMap<String,Object>(Map.of("manifestVersion", 1, "selectedServices", selected,
                "overrides", overrides, "failurePolicy", "ALL_OR_NOTHING", "maxParallelBuilds", 2));
        if (baseline!=null) body.put("reuseFromGroupId",baseline);
        String approval = json.writeValueAsString(body);
        var approve = groupRequest(url + "/" + group + "/approve", "approve-" + key, approval);
        var accepted = client.send(approve, HttpResponse.BodyHandlers.ofString());
        assertEquals(202, accepted.statusCode(), accepted.body());
        assertEquals(json.readTree(accepted.body()).required("data"),
                json.readTree(client.send(approve, HttpResponse.BodyHandlers.ofString()).body()).required("data"));
        assertEquals(count, db.queryForObject("""
                select count(*) from it_deployment.deployments d join it_source.sources s
                on d.source_snapshot_id=s.id and d.archive_checksum=s.archive_checksum
                where d.release_group_id=? and d.service_key is not null and s.deployment_id=?
                """, Integer.class, group, coordinator));
        return new Group(group, url + "/" + group, get, draft);
    }

    void incremental(HttpClient client, String host, ProcessBuilder coordinator, ProcessBuilder worker,
                     List<Process> processes) throws Exception {
        processes.add(worker.start());
        var services = List.of("app-1","app-2","app-3","app-4");
        var overrides = Map.of("app-3",Map.of("imageInputs",Map.of("S2D_IMAGE_BASE","app-1")));
        var original = approveGroup(client,host,services,overrides,"base",COMMIT,null);
        expectGroup(original.id(),"BUILD_SUCCEEDED");
        assertEquals(4,buildCount(original.id()));
        // Exercise two pinned commits without widening the production trust policy.
        var next = "b".repeat(40);
        for (var process : List.of(processes.getFirst(),processes.getLast())) {
            process.destroy();
            assertTrue(process.waitFor(25,TimeUnit.SECONDS));
        }
        for (var builder : List.of(coordinator,worker)) {
            builder.environment().put("RELEASE_BUILD_TRUSTED_SOURCE",GROUP_PROJECT+"@"+next);
            builder.redirectOutput(ProcessBuilder.Redirect.appendTo(builder.redirectOutput().file()));
            processes.add(builder.start());
        }
        await().atMost(Duration.ofSeconds(90)).ignoreExceptions().until(() ->
                client.send(HttpRequest.newBuilder(URI.create(host+"/actuator/health")).build(),
                        HttpResponse.BodyHandlers.discarding()).statusCode()==200);
        var changed = approveGroup(client,host,services,overrides,"changed",next,original.id());
        expectGroup(changed.id(),"BUILD_SUCCEEDED");
        assertEquals(3,buildCount(changed.id()));
        for (var key : services) {
            var before = child(original.id(),key);
            var after = child(changed.id(),key);
            if ("app-4".equals(key)) {
                assertNull(after.get("build_job_id"));
                assertEquals(before.get("image_digest"),after.get("image_digest"));
            } else {
                assertNotNull(after.get("build_job_id"));
                assertNotEquals(before.get("image_digest"),after.get("image_digest"));
            }
        }
        var unchanged = approveGroup(client,host,services,overrides,"same",next,changed.id());
        expectGroup(unchanged.id(),"BUILD_SUCCEEDED");
        assertEquals(0,buildCount(unchanged.id()));
        for (var key : services) assertEquals(child(changed.id(),key).get("image_digest"),
                child(unchanged.id(),key).get("image_digest"));
        System.out.println("Incremental builds 4 -> 3 -> 0, shared library, image consumer and registry digests verified");
    }

    private int buildCount(UUID group) {
        return db.queryForObject("""
                select count(*) from build_jobs j join it_deployment.deployments d on j.deployment_id=d.id
                where d.release_group_id=?
                """,Integer.class,group);
    }

    void verifyReleaseGroup(HttpClient client, String host, List<String> selected,
                                    Map<String, ?> overrides) throws Exception {
        var approved = approveGroup(client, host, selected, overrides);
        var group = approved.id();
        var draft = approved.draft();
        var get = approved.get();
        var project = GROUP_PROJECT;
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        int count = selected.size();
        await().atMost(Duration.ofSeconds(SELF ? 3600 : 150)).until(() -> db.queryForObject(
                "select status from it_deployment.release_groups where id=?", String.class, group)
                .matches("BUILD_SUCCEEDED|BUILD_FAILED|FAILED"));
        var built = json.readTree(client.send(get, HttpResponse.BodyHandlers.ofString()).body()).required("data");
        if (SELF) {
            assertEquals(COMMIT, draft.at("/proposal/draft/source/commitHash").asText());
            System.out.println("Self snapshot " + draft.at("/proposal/draft/source/sourceSnapshotId") + " group " + group);
            for (var row : db.queryForList("""
                    select d.service_key, j.id, j.attempt, j.started_at, j.finished_at, j.status,
                           j.error_code, j.image_digest, j.command::jsonb->'buildPlan'->>'appRoot' as root,
                           j.command::jsonb->'buildPlan'->>'buildContext' as context
                    from it_deployment.deployments d join build_jobs j on j.id=d.build_job_id
                    where d.release_group_id=? order by d.service_key
                    """, group)) System.out.println("Self job " + row);
        }
        assertEquals("BUILD_SUCCEEDED", built.path("status").asText(), built.path("children").toString());
        var jobs = db.queryForList("""
                select d.service_key,d.image_repository,d.image_tag,d.image_digest,j.id,
                       j.started_at,j.finished_at,a.created_at from it_deployment.deployments d
                join it_deployment.release_build_attempts a on a.job_id=d.build_job_id
                join build_jobs j on j.id=a.job_id and j.image_digest=a.image_digest
                where d.release_group_id=? and d.image_digest=a.image_digest and a.manifest_version=1
                order by d.service_key
                """, group);
        assertEquals(selected, jobs.stream().map(row -> row.get("service_key")).toList());
        assertEquals(count, db.queryForObject("""
                select count(*) from build_jobs j join it_deployment.deployments d on d.id=j.deployment_id
                where d.release_group_id=?
                """, Integer.class, group));
        assertEquals(count, db.queryForObject("""
                select count(*) from build_outbox o join it_deployment.deployments d on d.build_job_id=o.job_id
                join it_deployment.deployment_inbox_events i on i.event_id=o.event_id
                where d.release_group_id=? and o.topic='group.build.events' and i.outcome='APPLIED'
                and i.event_type='BuildCompletedEvent' and i.consumer_name='release-build-results'
                """, Integer.class, group));
        var first = jobs.get(0);
        var second = jobs.get(1);
        var start1 = (java.sql.Timestamp) first.get("started_at");
        var start2 = (java.sql.Timestamp) second.get("started_at");
        var end1 = (java.sql.Timestamp) first.get("finished_at");
        var end2 = (java.sql.Timestamp) second.get("finished_at");
        assertTrue(start1.before(end2) && start2.before(end1), "First two builds must overlap");
        if (selected.contains("app-3")) {
            var third = (java.sql.Timestamp) jobs.get(2).get("created_at");
            assertFalse(third.before(end1), "Image consumer reserved before producer completed");
        }
        assertEquals(count, built.at("/statusCounts/BUILD_SUCCEEDED").asInt());
        var digests = new java.util.HashSet<String>();
        for (var row : jobs) {
            String repository = "localhost:" + registry.getMappedPort(5000) + "/source2deploy/" + project
                    + "/" + row.get("service_key");
            assertEquals(repository, row.get("image_repository"));
            String tag = "sha-" + COMMIT.substring(0, 12) + "-job-" + row.get("id");
            assertEquals(tag, row.get("image_tag"));
            String manifest = "http://" + repository.replace("/source2deploy/", "/v2/source2deploy/") + "/manifests/" + tag;
            var verified = client.send(HttpRequest.newBuilder(URI.create(manifest))
                    .header("Accept", "application/vnd.oci.image.manifest.v1+json").build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, verified.statusCode());
            String digest = "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(verified.body()));
            assertEquals(row.get("image_digest"), digest);
            if (SELF) {
                var pinned = client.send(HttpRequest.newBuilder(URI.create(
                        manifest.substring(0, manifest.lastIndexOf('/') + 1) + digest))
                        .header("Accept", "application/vnd.oci.image.manifest.v1+json").build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, pinned.statusCode());
                assertArrayEquals(verified.body(), pinned.body());
                continue;
            }
            assertTrue(digests.add(digest));
            images.checkHttp((UUID) row.get("id"), repository, digest, (String) row.get("service_key"));
            if ("app-3".equals(row.get("service_key"))) {
                String blob = json.readTree(verified.body()).at("/config/digest").asText();
                var config = client.send(HttpRequest.newBuilder(URI.create(
                        manifest.substring(0, manifest.indexOf("/manifests/")) + "/blobs/" + blob)).build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(200, config.statusCode());
                assertEquals(first.get("image_repository") + "@" + first.get("image_digest"),
                        json.readTree(config.body()).at("/config/Labels/base").asText());
            }
        }
        assertEquals(0, db.queryForObject("""
                select count(*) from it_deployment.deployment_outbox_events o
                join it_deployment.deployments d on d.id=o.deployment_id
                where d.release_group_id=? and o.topic in ('infrastructure.events','group.infrastructure.events')
                """, Integer.class, group));
        await().atMost(Duration.ofSeconds(30)).until(() -> db.queryForObject("""
                select count(distinct deployment_id) from it_monitoring.deployment_logs
                where source_service='ReleaseBuild' and message like ?
                """, Integer.class, "group=" + group + " service=% attempt=1 % status=BUILD_SUCCEEDED %") == count);
        System.out.println("Workflow release-group " + selected + (SELF ? " verified by digest" : " verified by digest and HTTP") + ", concurrency 2, logs OK");
    }

    private static HttpRequest groupRequest(String path, String key, String body) {
        return HttpRequest.newBuilder(URI.create(path))
                .header("Content-Type", "application/json")
                .header("X-S2D-Gateway-Key", "e".repeat(64))
                .header("X-S2D-User-Subject", "fixture")
                .header("Idempotency-Key", key)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
    }
}
