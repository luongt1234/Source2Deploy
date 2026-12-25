package com.source2deploy.event.build;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.source2deploy.event.analysis.BuildPlanDto;
import com.source2deploy.event.registry.ImagePushedEvent;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class BuildEventCompatibilityTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final UUID job = UUID.randomUUID();
    private final UUID deployment = UUID.randomUUID();
    private final UUID stage = UUID.randomUUID();
    private final UUID project = UUID.randomUUID();
    private final UUID snapshot = UUID.randomUUID();
    private final Instant now = Instant.now();

    @Test
    void legacyJsonWithoutGroupKeepsTheOriginalWireShape() throws Exception {
        String body = """
                {"buildJobId":"%s","deploymentId":"%s","projectId":"%s","imageTag":"legacy"}
                """.formatted(job, deployment, project);
        assertEquals("legacy", json.readValue(body, BuildCompletedEvent.class).imageTag());
        ObjectNode command = json.readValue(body, ObjectNode.class);
        command.remove("imageTag");
        for (var type : new Class<?>[] {BuildRequestedEvent.class, BuildCompletedEvent.class,
                BuildFailedEvent.class, BuildCancelRequestedEvent.class}) {
            ObjectNode legacy = command.deepCopy();
            if (type == BuildCancelRequestedEvent.class) legacy.remove("projectId");
            var result = json.treeToValue(legacy, type);
            var encoded = json.valueToTree(result);
            assertEquals(job.toString(), encoded.path("buildJobId").asText());
            assertFalse(encoded.has("group"));
        }
        var audit = json.readValue("{\"deploymentId\":\"" + deployment + "\"}", ImagePushedEvent.class);
        assertFalse(json.valueToTree(audit).has("group"));
        assertFalse(json.valueToTree(audit).has("buildJobId"));
    }

    @Test
    void groupedEventsKeepTheirIdentityAcrossSerialization() throws Exception {
        var group = new BuildGroupRef(UUID.randomUUID(), "api", 2, snapshot);
        var plan = BuildPlanDto.existingDockerfile(snapshot, "api", ".", "api/Dockerfile", 8080);
        var request = new BuildRequestedEvent(job, deployment, stage, project, snapshot, "repo", "main",
                "a".repeat(40), "s3://bucket/source", "api/Dockerfile", "maven", plan, now,
                "f".repeat(64), 500L, now.plusSeconds(30), "user", group);
        for (Object value : new Object[] {
                request, new BuildCancelRequestedEvent(job, deployment, stage, group),
                new BuildCompletedEvent(job, deployment, stage, project, "repo", "tag", "digest", 1, now, group),
                new BuildFailedEvent(job, deployment, stage, project, "ERROR", "reason", null, now, group),
                new ImagePushedEvent(deployment, project, "repo", "digest", "url", now, job, stage, group)}) {
            assertEquals(value, json.readValue(json.writeValueAsBytes(value), value.getClass()));
        }
        for (String field : new String[]{"deadlineAt", "stageExecutionId", "sourceSnapshotId",
                "projectId", "buildPlan", "buildJobId", "deploymentId"}) {
            ObjectNode malformed = json.valueToTree(request);
            malformed.remove(field);
            assertThrows(JsonProcessingException.class,
                    () -> json.treeToValue(malformed, BuildRequestedEvent.class), field);
        }
        ObjectNode mismatch = json.valueToTree(request);
        mismatch.put("sourceSnapshotId", UUID.randomUUID().toString());
        assertThrows(JsonProcessingException.class, () -> json.treeToValue(mismatch, BuildRequestedEvent.class));
        assertThrows(IllegalArgumentException.class, () -> new BuildGroupRef(job, "api", 0, snapshot));
        assertThrows(IllegalArgumentException.class, () -> new BuildGroupRef(job, "../x", 1, snapshot));
    }
    @Test
    void imageInputsRequireGroupedDockerfilesAndDigestPinnedReferences() throws Exception {
        var group = new BuildGroupRef(UUID.randomUUID(), "api", 2, snapshot);
        var plan = BuildPlanDto.existingDockerfile(snapshot, "api", ".", "api/Dockerfile", 8080);
        var request = new BuildRequestedEvent(job, deployment, stage, project, snapshot, "repo", "main",
                "a".repeat(40), "s3://bucket/source", "api/Dockerfile", "docker", plan, now,
                "f".repeat(64), 500L, now.plusSeconds(30), "user", group);
        ObjectNode body = json.valueToTree(request);
        assertFalse(body.has("imageInputs"));
        var inputs = body.putObject("imageInputs");
        String repository = "localhost:5000/source2deploy/" + project + "/base";
        for (String invalid : new String[]{repository + ":latest", repository + "@sha256:abc",
                "user:password@" + repository + "@sha256:" + "a".repeat(64)}) {
            inputs.put("S2D_IMAGE_BASE", invalid);
            assertThrows(JsonProcessingException.class, () -> json.treeToValue(body, BuildRequestedEvent.class));
        }
        String image = repository + "@sha256:" + "a".repeat(64);
        inputs.put("S2D_IMAGE_BASE", image);
        assertEquals(image, json.treeToValue(body, BuildRequestedEvent.class).imageInputs().get("S2D_IMAGE_BASE"));
        body.remove("group");
        assertThrows(JsonProcessingException.class, () -> json.treeToValue(body, BuildRequestedEvent.class));
    }
}
