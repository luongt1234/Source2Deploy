package com.source2deploy.analyzerservice;

import com.source2deploy.analyzerservice.application.port.output.AnalysisEventPublisherPort;
import com.source2deploy.analyzerservice.application.service.AnalysisApplicationService;
import com.source2deploy.analyzerservice.domain.exception.AnalysisContractMismatchException;
import com.source2deploy.analyzerservice.domain.model.AnalysisJob;
import com.source2deploy.analyzerservice.domain.model.AnalysisStatus;
import com.source2deploy.analyzerservice.domain.model.BuildPlan;
import com.source2deploy.analyzerservice.domain.repository.AnalysisJobRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Testcontainers
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "spring.task.scheduling.enabled=false"
})
@AutoConfigureMockMvc(addFilters = false)
class AnalysisPersistenceIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("analyzer_db")
            .withUsername("postgres")
            .withPassword("postgres");

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired
    private AnalysisApplicationService analysisService;

    @Autowired
    private AnalysisJobRepository repository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private AnalysisEventPublisherPort publisher;

    @Test
    void shouldPersistBuildPlanReplaySameTerminalEventIdAndReadLegacyV1Row(@TempDir Path tempDir) throws Exception {
        // 1. Verify legacy V1-only row (null V2 metadata) reads back cleanly
        UUID legacyId = UUID.randomUUID();
        UUID legacyDeploymentId = UUID.randomUUID();
        UUID legacyProjectId = UUID.randomUUID();
        jdbcTemplate.update("""
                INSERT INTO analysis_jobs (id, deployment_id, project_id, status, detected_language, detected_framework,
                                           runtime_version, build_tool, port, dockerfile_path)
                VALUES (?, ?, ?, 'COMPLETED', 'Java', 'Spring Boot', '21', 'maven', 8080, 'Dockerfile')
                """, legacyId, legacyDeploymentId, legacyProjectId);

        AnalysisJob legacyJob = analysisService.getJobById(legacyId);
        assertEquals("COMPLETED", legacyJob.getStatus());
        assertEquals("Java", legacyJob.getResult().detectedLanguage());
        assertEquals(8080, legacyJob.getResult().port());

        // 2. Create real Spring Boot fixture on disk
        Path repoDir = tempDir.resolve("spring-app");
        Files.createDirectories(repoDir.resolve("src/main/java/com/demo"));
        Files.createDirectories(repoDir.resolve("src/main/resources"));
        Files.writeString(repoDir.resolve("pom.xml"),
                "<project><properties><java.version>21</java.version></properties>" +
                        "<dependencies><dependency><artifactId>spring-boot-starter-web</artifactId></dependency></dependencies></project>");
        Files.writeString(repoDir.resolve("src/main/java/com/demo/App.java"),
                "@SpringBootApplication public class App { public static void main(String[] args) {} }");
        Files.writeString(repoDir.resolve("src/main/resources/application.yml"), "server:\n  port: 9091\n");

        UUID commandId = UUID.randomUUID();
        UUID deploymentId = UUID.randomUUID();
        UUID executionId = UUID.randomUUID();
        UUID projectId = UUID.randomUUID();
        UUID snapshotId = UUID.randomUUID();

        reset(publisher);
        AnalysisApplicationService.PipelineAnalysisCommand cmd = new AnalysisApplicationService.PipelineAnalysisCommand(
                commandId, deploymentId, executionId, projectId, snapshotId,
                "https://github.com/org/demo", "main", "abc1234", repoDir.toString(), null
        );

        AnalysisApplicationService.AnalysisExecutionResult first = analysisService.executePipelineAnalysis(cmd);
        assertEquals(AnalysisApplicationService.ExecutionDisposition.COMPLETED, first.disposition());
        assertEquals(AnalysisStatus.COMPLETED, first.job().getStatusEnum());
        assertNotNull(first.job().getTerminalEventId());
        assertEquals(BuildPlan.Mode.GENERATED_CONFIG, first.job().getResult().buildPlan().mode());
        assertEquals(9091, first.job().getResult().port());
        assertEquals(executionId, first.job().getStageExecutionId());

        // Reload from DB and verify full fidelity
        AnalysisJob reloaded = repository.findById(commandId).orElseThrow();
        assertEquals(first.job().getTerminalEventId(), reloaded.getTerminalEventId());
        assertEquals(BuildPlan.Mode.GENERATED_CONFIG, reloaded.getResult().buildPlan().mode());
        assertFalse(reloaded.getResult().signals().isEmpty());

        // 3. Replay same commandId -> emits exact same terminalEventId without re-running
        AnalysisApplicationService.AnalysisExecutionResult replay = analysisService.executePipelineAnalysis(cmd);
        assertEquals(AnalysisApplicationService.ExecutionDisposition.REPLAYED, replay.disposition());
        assertEquals(first.job().getTerminalEventId(), replay.job().getTerminalEventId());

        ArgumentCaptor<AnalysisJob> publishedCaptor = ArgumentCaptor.forClass(AnalysisJob.class);
        verify(publisher, times(2)).publishAnalysisCompleted(publishedCaptor.capture(), eq(executionId), eq(snapshotId));
        assertEquals(publishedCaptor.getAllValues().get(0).getTerminalEventId(),
                publishedCaptor.getAllValues().get(1).getTerminalEventId());

        // 4. Same commandId with different projectId -> contract mismatch error
        AnalysisApplicationService.PipelineAnalysisCommand mismatched = new AnalysisApplicationService.PipelineAnalysisCommand(
                commandId, deploymentId, executionId, UUID.randomUUID(), snapshotId,
                "https://github.com/org/demo", "main", "abc1234", repoDir.toString(), null
        );
        assertThrows(AnalysisContractMismatchException.class,
                () -> analysisService.executePipelineAnalysis(mismatched));

        // 5. Expired lease reclaim + stale worker guard
        UUID leaseJobId = UUID.randomUUID();
        UUID token1 = UUID.randomUUID();
        UUID token2 = UUID.randomUUID();
        Instant t0 = Instant.now().minusSeconds(60);
        AnalysisJobRepository.ClaimResult c1 = repository.claimOrGet(new AnalysisJobRepository.ClaimRequest(
                leaseJobId, UUID.randomUUID(), UUID.randomUUID(), projectId, snapshotId,
                com.source2deploy.analyzerservice.domain.model.AnalysisSourceType.PIPELINE,
                null, null, null, repoDir.toString(), null, "worker-1", token1, t0, t0.plusSeconds(10)
        ));
        assertEquals(AnalysisJobRepository.ClaimOutcome.CLAIMED, c1.outcome());

        // Worker 2 reclaims after lease expiry
        Instant t1 = Instant.now();
        AnalysisJobRepository.ClaimResult c2 = repository.claimOrGet(new AnalysisJobRepository.ClaimRequest(
                leaseJobId, c1.job().getDeploymentId(), c1.job().getStageExecutionId(), projectId, snapshotId,
                com.source2deploy.analyzerservice.domain.model.AnalysisSourceType.PIPELINE,
                null, null, null, repoDir.toString(), null, "worker-2", token2, t1, t1.plusSeconds(60)
        ));
        assertEquals(AnalysisJobRepository.ClaimOutcome.CLAIMED, c2.outcome());

        // Stale worker 1 tries to commit -> rejected
        Optional<AnalysisJob> staleCommit = repository.commitFailed(
                leaseJobId, token1, "STALE", "stale", java.util.List.of(), java.util.List.of(), java.util.List.of(),
                UUID.randomUUID(), Instant.now());
        assertTrue(staleCommit.isEmpty(), "Stale worker must not overwrite reclaimed job");

        // 6. Manual REST trigger (no deploymentId) -> persists & does NOT publish pipeline event
        reset(publisher);
        String body = """
                {
                  "projectId": "%s",
                  "sourceSnapshotId": "%s",
                  "storagePath": "%s"
                }
                """.formatted(projectId, snapshotId, repoDir.toString().replace("\\", "\\\\"));

        String responseJson = mockMvc.perform(post("/api/v1/analyzer/jobs/trigger")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.result.detectedLanguage").value("Java"))
                .andExpect(jsonPath("$.result.port").value(9091))
                .andReturn().getResponse().getContentAsString();

        verify(publisher, never()).publishAnalysisCompleted(any(), any(), any());
        verify(publisher, never()).publishAnalysisFailed(any(), any(), any(), any());

        // V1 GET endpoint still works
        mockMvc.perform(get("/api/v1/analyzer/jobs/" + commandId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(commandId.toString()))
                .andExpect(jsonPath("$.status").value("COMPLETED"));

        // 7. Localized error responses (en vs vi) for 404 & 400
        UUID missingId = UUID.randomUUID();
        mockMvc.perform(get("/api/v1/analyzer/jobs/" + missingId).header("Accept-Language", "en"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ANALYSIS_JOB_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Analysis job not found with id: " + missingId));

        mockMvc.perform(get("/api/v1/analyzer/jobs/" + missingId).header("Accept-Language", "vi"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ANALYSIS_JOB_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Không tìm thấy tác vụ phân tích với mã: " + missingId));

        mockMvc.perform(post("/api/v1/analyzer/jobs/trigger")
                        .header("Accept-Language", "vi")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ANALYZER_FIELD_REQUIRED"))
                .andExpect(jsonPath("$.message").value("Trường projectId không được để trống"));
    }
}
