package com.searchnightmare.ingestion;

import java.time.Instant;
import java.util.List;

public final class IngestionModels {

    private IngestionModels() {}

    public enum JobStatus {
        QUEUED, SPLITTING, INGESTING, INDEXING, COMPLETED, FAILED
    }

    public record IngestionJobRequest(
            int analysisId,
            String preset,
            List<String> customSeeds,
            int totalSeeds,
            int variantsPerSeed,
            int batchSize,
            int workerConcurrency,
            int maxApiQps,
            int simulatedLatencyMs,
            int rateLimit429Pct,
            boolean useCache,
            boolean buildIndexesAfterLoad,
            List<String> targetEngines
    ) {
        public int safeBatchSize() { return Math.max(1, Math.min(batchSize > 0 ? batchSize : 100, 100)); }
        public int safeVariantsPerSeed() { return Math.max(1, Math.min(variantsPerSeed > 0 ? variantsPerSeed : 50, 500)); }
        public int safeWorkerConcurrency() { return Math.max(1, Math.min(workerConcurrency > 0 ? workerConcurrency : 8, 32)); }
        public int safeMaxApiQps() { return Math.max(1, Math.min(maxApiQps > 0 ? maxApiQps : 80, 500)); }
        public int safeTotalSeeds() { return Math.max(10, Math.min(totalSeeds > 0 ? totalSeeds : 1000, 200_000)); }
    }

    public record SeedBatchMessage(
            String jobId,
            int analysisId,
            int batchNumber,
            int totalBatches,
            List<String> seeds,
            int variantsPerSeed,
            int simulatedLatencyMs,
            int rateLimit429Pct
    ) {}

    public record JobSnapshot(
            String jobId,
            int analysisId,
            JobStatus status,
            String transportMode,
            List<String> targetEngines,
            int totalSeedsInput,
            int uniqueSeeds,
            int cacheHitSeeds,
            int seedsToFetch,
            int batchSize,
            int totalBatches,
            int completedBatches,
            int retried429Count,
            int dlqBatches,
            long rowsIngested,
            long rowsFromCache,
            long rowsFromApi,
            long apiCallsMade,
            long flushCount,
            double currentRowsPerSec,
            long apiDurationMs,
            long dbWriteDurationMs,
            long indexBuildDurationMs,
            long totalDurationMs,
            double progressPct,
            Instant startedAt,
            Instant finishedAt,
            String errorMessage,
            List<String> recentEvents
    ) {}
}
