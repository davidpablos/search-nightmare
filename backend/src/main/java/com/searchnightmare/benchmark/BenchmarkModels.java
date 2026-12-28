package com.searchnightmare.benchmark;

import java.time.Instant;
import java.util.List;

public final class BenchmarkModels {

    private BenchmarkModels() {}

    public record HardwareSummary(
            String os,
            int hostCpuCores,
            long hostTotalRamMb,
            String javaVersion,
            String containerLimits
    ) {}

    public record QueryBenchmarkResult(
            String queryId,
            String name,
            String description,
            String category,
            boolean supported,
            double coldMs,
            double warmMinMs,
            double warmP50Ms,
            double warmP95Ms,
            double warmAvgMs,
            double warmMaxMs,
            long matchedRows,
            boolean exactTotal,
            String executedQuery,
            String notes
    ) {}

    public record EngineBenchmarkResult(
            String engineId,
            String engineName,
            String category,
            String matchSemantics,
            String status,
            String errorMessage,
            long rowsLoaded,
            long loadTimeMs,
            double loadRowsPerSec,
            long indexBuildTimeMs,
            long totalReadyTimeMs,
            double dataSizeMb,
            double indexSizeMb,
            double totalDiskMb,
            double peakContainerRamMb,
            List<QueryBenchmarkResult> queries
    ) {}

    public record BenchmarkSuiteResult(
            String runId,
            Instant timestamp,
            long rowCount,
            int numAnalyses,
            double csvSizeMb,
            int warmIterations,
            HardwareSummary hardware,
            List<EngineBenchmarkResult> engines
    ) {}
}
