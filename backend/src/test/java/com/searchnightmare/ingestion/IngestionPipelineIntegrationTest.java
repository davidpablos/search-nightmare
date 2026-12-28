package com.searchnightmare.ingestion;

import com.searchnightmare.config.NightmareProperties;
import com.searchnightmare.ingestion.IngestionModels.IngestionJobRequest;
import com.searchnightmare.ingestion.IngestionModels.JobSnapshot;
import com.searchnightmare.ingestion.IngestionModels.JobStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IngestionPipelineIntegrationTest {

    @TempDir
    static Path tempDir;

    @LocalServerPort
    int port;

    @Autowired
    IngestionPipelineService pipelineService;

    @Autowired
    NightmareProperties properties;

    @DynamicPropertySource
    static void overrideProps(DynamicPropertyRegistry reg) {
        reg.add("nightmare.engines.duckdb.parquet-path", () -> tempDir.resolve("ingest_test.parquet").toString());
        reg.add("nightmare.data-dir", () -> tempDir.toString());
        reg.add("nightmare.valkey.port", () -> 16379); // force L1 Caffeine fallback in unit test
        reg.add("spring.rabbitmq.port", () -> 15679); // force in-memory fallback in isolated unit test
    }

    @Test
    void runsEndToEndIngestionWith429RetriesAndDeduplicationCache() throws Exception {
        properties.getMockApi().setBaseUrl("http://localhost:" + port);
        pipelineService.clearCache();

        List<String> seeds = List.of(
                "zapatillas running nike", "zapatillas running nike", // duplicate input
                "portatil gaming asus", "hotel todo incluido madrid", "aspirador dyson"
        );

        // Run #1: Cold cache + 20% 429 rate-limit simulation -> retries and succeeds
        IngestionJobRequest req1 = new IngestionJobRequest(
                77, "all", seeds, 5, 10, 2, 4, 200, 5, 20, true, true, List.of("duckdb")
        );
        JobSnapshot snap1 = awaitCompletion(pipelineService.startJob(req1).jobId());
        assertThat(snap1.status()).isEqualTo(JobStatus.COMPLETED);
        assertThat(snap1.totalSeedsInput()).isEqualTo(5);
        assertThat(snap1.uniqueSeeds()).isEqualTo(4);
        assertThat(snap1.cacheHitSeeds()).isEqualTo(0);
        assertThat(snap1.rowsIngested()).isEqualTo(40); // 4 unique seeds * 10 variants
        assertThat(snap1.apiCallsMade()).isGreaterThanOrEqualTo(2);

        // Run #2: Warm 30-day deduplication cache -> 100% cache hit, ZERO API calls!
        IngestionJobRequest req2 = new IngestionJobRequest(
                78, "all", seeds, 5, 10, 2, 4, 200, 5, 0, true, true, List.of("duckdb")
        );
        JobSnapshot snap2 = awaitCompletion(pipelineService.startJob(req2).jobId());
        assertThat(snap2.status()).isEqualTo(JobStatus.COMPLETED);
        assertThat(snap2.cacheHitSeeds()).isEqualTo(4);
        assertThat(snap2.apiCallsMade()).isEqualTo(0);
        assertThat(snap2.rowsFromCache()).isEqualTo(40);
        assertThat(snap2.rowsIngested()).isEqualTo(40);
    }

    private JobSnapshot awaitCompletion(String jobId) throws InterruptedException {
        for (int i = 0; i < 120; i++) {
            JobSnapshot s = pipelineService.getJob(jobId);
            if (s.status() == JobStatus.COMPLETED || s.status() == JobStatus.FAILED) {
                return s;
            }
            Thread.sleep(100);
        }
        return pipelineService.getJob(jobId);
    }
}
