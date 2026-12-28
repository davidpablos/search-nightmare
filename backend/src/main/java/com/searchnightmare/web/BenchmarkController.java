package com.searchnightmare.web;

import com.searchnightmare.benchmark.BenchmarkModels.BenchmarkSuiteResult;
import com.searchnightmare.benchmark.BenchmarkQueryCatalog;
import com.searchnightmare.benchmark.BenchmarkRunnerService;
import com.searchnightmare.domain.EngineType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@RestController
@RequestMapping("/api/benchmarks")
public class BenchmarkController {

    private final BenchmarkRunnerService benchmarkService;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicReference<String> lastRunMessage = new AtomicReference<>("Idle");

    public BenchmarkController(BenchmarkRunnerService benchmarkService) {
        this.benchmarkService = benchmarkService;
    }

    public record RunBenchmarkRequest(
            long rows,
            int numAnalyses,
            int warmIterations,
            List<String> engines
    ) {}

    @GetMapping("/latest")
    public ResponseEntity<?> latest() {
        BenchmarkSuiteResult latest = benchmarkService.loadLatestResult();
        if (latest == null) {
            return ResponseEntity.ok(Map.of("hasResults", false));
        }
        return ResponseEntity.ok(latest);
    }

    @GetMapping("/runs")
    public List<BenchmarkSuiteResult> listRuns() {
        return benchmarkService.listAllResults();
    }

    @GetMapping("/queries")
    public List<BenchmarkQueryCatalog.QuerySpec> queryCatalog() {
        return BenchmarkQueryCatalog.all();
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return Map.of("running", running.get(), "message", lastRunMessage.get());
    }

    @PostMapping("/run")
    public ResponseEntity<?> triggerRun(@RequestBody RunBenchmarkRequest req) {
        if (!running.compareAndSet(false, true)) {
            return ResponseEntity.status(409).body(Map.of("error", "A benchmark run is already in progress"));
        }
        long rows = Math.max(10_000, Math.min(req.rows() > 0 ? req.rows() : 500_000, 20_000_000));
        int analyses = Math.max(1, Math.min(req.numAnalyses() > 0 ? req.numAnalyses() : 5, 20));
        int warm = Math.max(1, Math.min(req.warmIterations() > 0 ? req.warmIterations() : 5, 20));
        List<EngineType> targets = (req.engines() == null || req.engines().isEmpty())
                ? List.of(EngineType.values())
                : req.engines().stream().map(EngineType::fromId).toList();
        String runId = "ui-bench-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now());
        lastRunMessage.set("Running " + runId + " (" + rows + " rows) across " + targets.size() + " engines...");

        Thread.ofVirtual().name("ui-benchmark-" + runId).start(() -> {
            try {
                benchmarkService.runAndSave(runId, targets, rows, analyses, warm, false);
                lastRunMessage.set("Completed " + runId);
            } catch (Exception e) {
                lastRunMessage.set("Failed: " + e.getMessage());
            } finally {
                running.set(false);
            }
        });

        return ResponseEntity.accepted().body(Map.of("runId", runId, "status", "STARTED"));
    }
}
