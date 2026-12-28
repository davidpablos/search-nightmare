package com.searchnightmare.benchmark;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.searchnightmare.benchmark.BenchmarkModels.*;
import com.searchnightmare.config.NightmareProperties;
import com.searchnightmare.domain.EngineType;
import com.searchnightmare.domain.SearchResult;
import com.searchnightmare.engine.EngineRegistry;
import com.searchnightmare.engine.SearchEngineAdapter;
import com.searchnightmare.generator.MarketingDatasetGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;

/**
 * Orchestrates deterministic, apples-to-apples multi-engine benchmarks,
 * saves structured JSON reports, supports merging isolated single-engine Docker runs,
 * and generates a publication-grade Markdown comparison report.
 */
@Service
public class BenchmarkRunnerService {

    private static final Logger log = LoggerFactory.getLogger(BenchmarkRunnerService.class);

    private final MarketingDatasetGenerator generator;
    private final EngineRegistry registry;
    private final NightmareProperties props;
    private final ObjectMapper mapper;

    public BenchmarkRunnerService(MarketingDatasetGenerator generator,
                                  EngineRegistry registry,
                                  NightmareProperties props,
                                  ObjectMapper mapper) {
        this.generator = generator;
        this.registry = registry;
        this.props = props;
        this.mapper = mapper.copy().enable(SerializationFeature.INDENT_OUTPUT);
    }

    public Path ensureDataset(long rowCount, int numAnalyses) throws IOException {
        Path dataDir = Path.of(props.getDataDir()).toAbsolutePath().normalize();
        Files.createDirectories(dataDir);
        Path csvPath = dataDir.resolve("dataset_" + rowCount + ".csv");
        if (Files.exists(csvPath) && Files.size(csvPath) > 1000) {
            log.info("Reusing existing deterministic dataset: {} ({} MB)",
                    csvPath, String.format(Locale.US, "%.1f", Files.size(csvPath) / (1024.0 * 1024.0)));
            return csvPath;
        }
        log.info("Generating deterministic dataset: {} rows across {} analyses...", rowCount, numAnalyses);
        return generator.generateCsvDataset(csvPath, rowCount, numAnalyses, 20260808L,
                n -> log.info("  Generated {} / {} rows...", n, rowCount));
    }

    public BenchmarkSuiteResult runAndSave(String runId, List<EngineType> engines, long rowCount,
                                           int numAnalyses, int warmIterations, boolean mergeIntoExisting) throws Exception {
        Path csvPath = ensureDataset(rowCount, numAnalyses);
        double csvSizeMb = Math.round((Files.size(csvPath) / (1024.0 * 1024.0)) * 10.0) / 10.0;

        Map<String, EngineBenchmarkResult> mergedEngines = new LinkedHashMap<>();
        Path resultsDir = Path.of(props.getBenchmarkResultsDir()).toAbsolutePath().normalize();
        Files.createDirectories(resultsDir);
        Path runFile = resultsDir.resolve(runId + ".json");

        if (mergeIntoExisting && Files.exists(runFile)) {
            BenchmarkSuiteResult existing = mapper.readValue(runFile.toFile(), BenchmarkSuiteResult.class);
            for (EngineBenchmarkResult er : existing.engines()) {
                mergedEngines.put(er.engineId(), er);
            }
        }

        for (EngineType engineType : engines) {
            EngineBenchmarkResult result = benchmarkSingleEngine(engineType, csvPath, rowCount, numAnalyses, warmIterations);
            mergedEngines.put(result.engineId(), result);
        }

        // Preserve canonical EngineType ordering
        List<EngineBenchmarkResult> ordered = new ArrayList<>();
        for (EngineType et : EngineType.values()) {
            if (mergedEngines.containsKey(et.id())) {
                ordered.add(mergedEngines.get(et.id()));
            }
        }

        BenchmarkSuiteResult suite = new BenchmarkSuiteResult(
                runId,
                Instant.now(),
                rowCount,
                numAnalyses,
                csvSizeMb,
                warmIterations,
                detectHardware(),
                ordered
        );

        mapper.writeValue(runFile.toFile(), suite);
        mapper.writeValue(resultsDir.resolve("latest.json").toFile(), suite);
        writeMarkdownReport(suite, resultsDir.getParent().resolve("BENCHMARK_REPORT.md"));

        log.info("Benchmark results saved to {} and BENCHMARK_REPORT.md", runFile);
        return suite;
    }

    public EngineBenchmarkResult benchmarkSingleEngine(EngineType engineType, Path csvPath, long expectedRows,
                                                       int numAnalyses, int warmIterations) {
        SearchEngineAdapter adapter = registry.get(engineType);
        log.info("==================================================================");
        log.info("BENCHMARKING: {} ({} rows)", engineType.displayName(), expectedRows);
        log.info("==================================================================");

        if (!adapter.isAvailable()) {
            log.warn("Engine {} is not reachable — skipping", engineType.id());
            return new EngineBenchmarkResult(
                    engineType.id(), engineType.displayName(), engineType.category(), engineType.matchSemantics(),
                    "SKIPPED", "Engine container is not reachable",
                    0, 0, 0, 0, 0, 0, 0, 0, 0, List.of()
            );
        }

        try (DockerStatsMonitor ramMonitor = new DockerStatsMonitor(engineType.dockerContainerName())) {
            log.info("[{}] Resetting schema...", engineType.id());
            adapter.resetSchema(numAnalyses);

            log.info("[{}] Bulk-loading CSV ({})...", engineType.id(), csvPath.getFileName());
            long loadStart = System.nanoTime();
            long rowsLoaded = adapter.loadFromCsv(csvPath, numAnalyses);
            long loadMs = (System.nanoTime() - loadStart) / 1_000_000L;
            double loadRps = loadMs > 0 ? Math.round((rowsLoaded * 1000.0 / loadMs) * 10.0) / 10.0 : 0.0;
            log.info("[{}] Loaded {} rows in {} ms ({} rows/s)", engineType.id(), rowsLoaded, loadMs, loadRps);

            log.info("[{}] Building/materializing indexes...", engineType.id());
            long indexMs = adapter.buildIndexes();
            long totalReadyMs = loadMs + indexMs;
            log.info("[{}] Indexes ready in {} ms (total ready: {} ms)", engineType.id(), indexMs, totalReadyMs);

            SearchEngineAdapter.StorageStats stats = adapter.storageStats();
            log.info("[{}] Storage: rows={}, data={} MB, indexes={} MB, total={} MB",
                    engineType.id(), stats.rowCount(),
                    String.format(Locale.US, "%.1f", stats.dataMb()),
                    String.format(Locale.US, "%.1f", stats.indexMb()),
                    String.format(Locale.US, "%.1f", stats.totalMb()));

            List<QueryBenchmarkResult> queryResults = new ArrayList<>();
            for (BenchmarkQueryCatalog.QuerySpec spec : BenchmarkQueryCatalog.all()) {
                queryResults.add(runQuerySpec(adapter, spec, warmIterations));
            }

            double peakRam = ramMonitor.peakRamMb();
            log.info("[{}] DONE! Peak RAM: {} MB", engineType.id(), peakRam);

            return new EngineBenchmarkResult(
                    engineType.id(),
                    engineType.displayName(),
                    engineType.category(),
                    engineType.matchSemantics(),
                    "SUCCESS",
                    null,
                    rowsLoaded,
                    loadMs,
                    loadRps,
                    indexMs,
                    totalReadyMs,
                    round1(stats.dataMb()),
                    round1(stats.indexMb()),
                    round1(stats.totalMb()),
                    peakRam,
                    queryResults
            );
        } catch (Exception e) {
            log.error("[{}] Benchmark FAILED: {}", engineType.id(), e.getMessage(), e);
            return new EngineBenchmarkResult(
                    engineType.id(), engineType.displayName(), engineType.category(), engineType.matchSemantics(),
                    "FAILED", e.getMessage(),
                    0, 0, 0, 0, 0, 0, 0, 0, 0, List.of()
            );
        }
    }

    private QueryBenchmarkResult runQuerySpec(SearchEngineAdapter adapter, BenchmarkQueryCatalog.QuerySpec spec, int warmIterations) {
        if (spec.requiresAggregates() && !adapter.supportsAggregates()) {
            log.info("  [{}] {} -> UNSUPPORTED (engine lacks native AVG/SUM aggregations)", adapter.type().id(), spec.id());
            return new QueryBenchmarkResult(
                    spec.id(), spec.name(), spec.description(), spec.category(), false,
                    0, 0, 0, 0, 0, 0, -1, false, "",
                    "Engine does not natively support SQL-style AVG/SUM aggregations"
            );
        }

        try {
            // Cold run
            SearchResult coldRes = adapter.search(spec.filter());
            double coldMs = round2(coldRes.queryTimeMs());
            long matched = coldRes.totalMatches() >= 0 ? coldRes.totalMatches() : coldRes.rows().size();
            boolean exactTotal = coldRes.exactTotal();
            String executedQuery = coldRes.executedQuery();

            // Warm runs
            int runs = Math.max(1, warmIterations);
            double[] warmTimes = new double[runs];
            for (int i = 0; i < runs; i++) {
                SearchResult r = adapter.search(spec.filter());
                warmTimes[i] = r.queryTimeMs();
            }
            Arrays.sort(warmTimes);
            double min = round2(warmTimes[0]);
            double max = round2(warmTimes[runs - 1]);
            double p50 = round2(percentile(warmTimes, 0.50));
            double p95 = round2(percentile(warmTimes, 0.95));
            double avg = round2(Arrays.stream(warmTimes).average().orElse(0));

            log.info("  [{}] {} ({}) -> cold={}ms | warm p50={}ms | p95={}ms | matches={}",
                    adapter.type().id(), spec.id(), spec.name(), coldMs, p50, p95, matched);

            return new QueryBenchmarkResult(
                    spec.id(), spec.name(), spec.description(), spec.category(), true,
                    coldMs, min, p50, p95, avg, max, matched, exactTotal, executedQuery, null
            );
        } catch (Exception e) {
            log.warn("  [{}] {} FAILED: {}", adapter.type().id(), spec.id(), e.getMessage());
            return new QueryBenchmarkResult(
                    spec.id(), spec.name(), spec.description(), spec.category(), false,
                    0, 0, 0, 0, 0, 0, -1, false, "", "Error: " + e.getMessage()
            );
        }
    }

    public BenchmarkSuiteResult loadLatestResult() {
        Path latest = Path.of(props.getBenchmarkResultsDir()).toAbsolutePath().normalize().resolve("latest.json");
        if (!Files.exists(latest)) return null;
        try {
            return mapper.readValue(latest.toFile(), BenchmarkSuiteResult.class);
        } catch (Exception e) {
            log.warn("Failed to read latest benchmark result", e);
            return null;
        }
    }

    public List<BenchmarkSuiteResult> listAllResults() {
        Path dir = Path.of(props.getBenchmarkResultsDir()).toAbsolutePath().normalize();
        if (!Files.exists(dir)) return List.of();
        List<BenchmarkSuiteResult> results = new ArrayList<>();
        try (Stream<Path> files = Files.list(dir)) {
            files.filter(p -> p.toString().endsWith(".json") && !p.getFileName().toString().equals("latest.json"))
                    .sorted(Comparator.reverseOrder())
                    .forEach(p -> {
                        try {
                            results.add(mapper.readValue(p.toFile(), BenchmarkSuiteResult.class));
                        } catch (Exception ignored) {
                        }
                    });
        } catch (IOException ignored) {
        }
        return results;
    }

    public void writeMarkdownReport(BenchmarkSuiteResult suite, Path outputPath) throws IOException {
        StringBuilder md = new StringBuilder();
        md.append("# Search Nightmare — Multi-Engine Benchmark Report\n\n");
        md.append(String.format(Locale.US,
                "- **Run ID:** `%s`\n- **Timestamp:** `%s`\n- **Dataset:** `%,d` rows (%d analyses, `%.1f MB` raw CSV)\n- **Warm iterations per query:** `%d`\n- **Hardware:** `%s`, %d host CPUs, %d MB host RAM, Java `%s`\n- **Container Limits:** `%s`\n\n",
                suite.runId(), suite.timestamp(), suite.rowCount(), suite.numAnalyses(), suite.csvSizeMb(),
                suite.warmIterations(), suite.hardware().os(), suite.hardware().hostCpuCores(),
                suite.hardware().hostTotalRamMb(), suite.hardware().javaVersion(), suite.hardware().containerLimits()));

        md.append("## 1. Ingestion, Indexing & Storage Footprint\n\n");
        md.append("| Engine | Status | Bulk Load | Throughput | Index Build | Total Ready | Data (MB) | Indexes (MB) | Total Disk (MB) | Peak RAM (MB) |\n");
        md.append("| :--- | :---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |\n");
        for (EngineBenchmarkResult e : suite.engines()) {
            if (!"SUCCESS".equals(e.status())) {
                md.append(String.format(Locale.US, "| **%s** | %s | - | - | - | - | - | - | - | - |\n",
                        e.engineName(), e.status()));
                continue;
            }
            md.append(String.format(Locale.US,
                    "| **%s** | %s | %.2fs | %,.0f r/s | %.2fs | **%.2fs** | %.1f | %.1f | **%.1f** | %.1f |\n",
                    e.engineName(), e.status(),
                    e.loadTimeMs() / 1000.0, e.loadRowsPerSec(),
                    e.indexBuildTimeMs() / 1000.0, e.totalReadyTimeMs() / 1000.0,
                    e.dataSizeMb(), e.indexSizeMb(), e.totalDiskMb(), e.peakContainerRamMb()));
        }

        md.append("\n## 2. Query Latency Matrix — Warm p50 (ms)\n\n");
        List<EngineBenchmarkResult> okEngines = suite.engines().stream()
                .filter(e -> "SUCCESS".equals(e.status())).toList();

        md.append("| Query | Description |");
        for (EngineBenchmarkResult e : okEngines) md.append(" ").append(e.engineId()).append(" |");
        md.append("\n| :--- | :--- |");
        for (int i = 0; i < okEngines.size(); i++) md.append(" ---: |");
        md.append("\n");

        for (BenchmarkQueryCatalog.QuerySpec spec : BenchmarkQueryCatalog.all()) {
            md.append("| **").append(spec.id()).append("** | ").append(spec.name()).append(" |");
            for (EngineBenchmarkResult e : okEngines) {
                QueryBenchmarkResult qr = e.queries().stream()
                        .filter(q -> q.queryId().equals(spec.id())).findFirst().orElse(null);
                if (qr == null || !qr.supported()) {
                    md.append(" N/A |");
                } else {
                    md.append(String.format(Locale.US, " %.1f ms |", qr.warmP50Ms()));
                }
            }
            md.append("\n");
        }

        md.append("\n## 3. Cold vs Warm p95 Latency & Match Count Verification\n\n");
        for (BenchmarkQueryCatalog.QuerySpec spec : BenchmarkQueryCatalog.all()) {
            md.append("### ").append(spec.id()).append(" — ").append(spec.name()).append("\n");
            md.append("> ").append(spec.description()).append("\n\n");
            md.append("| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |\n");
            md.append("| :--- | ---: | ---: | ---: | ---: | :--- |\n");
            for (EngineBenchmarkResult e : okEngines) {
                QueryBenchmarkResult qr = e.queries().stream()
                        .filter(q -> q.queryId().equals(spec.id())).findFirst().orElse(null);
                if (qr == null) continue;
                if (!qr.supported()) {
                    md.append(String.format(Locale.US, "| %s | - | - | - | - | %s |\n",
                            e.engineName(), qr.notes() != null ? qr.notes() : "Unsupported"));
                } else {
                    md.append(String.format(Locale.US, "| %s | %.1f | %.1f | %.1f | %,d%s | %s |\n",
                            e.engineName(), qr.coldMs(), qr.warmP50Ms(), qr.warmP95Ms(),
                            qr.matchedRows(), qr.exactTotal() ? "" : "+", e.matchSemantics()));
                }
            }
            md.append("\n");
        }

        Files.writeString(outputPath, md.toString());
    }

    private HardwareSummary detectHardware() {
        long ramMb = 0;
        try {
            for (String line : Files.readAllLines(Path.of("/proc/meminfo"))) {
                if (line.startsWith("MemTotal:")) {
                    ramMb = Long.parseLong(line.trim().split("\\s+")[1]) / 1024L;
                    break;
                }
            }
        } catch (Exception ignored) {
        }
        return new HardwareSummary(
                System.getProperty("os.name") + " " + System.getProperty("os.version"),
                Runtime.getRuntime().availableProcessors(),
                ramMb,
                System.getProperty("java.version"),
                "6 GB RAM / 8 CPUs per engine container (isolated runs)"
        );
    }

    private static double percentile(double[] sorted, double p) {
        if (sorted.length == 0) return 0;
        int idx = (int) Math.ceil(p * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, idx))];
    }

    private static double round1(double v) { return Math.round(v * 10.0) / 10.0; }
    private static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
}
