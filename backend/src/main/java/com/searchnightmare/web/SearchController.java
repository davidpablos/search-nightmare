package com.searchnightmare.web;

import com.searchnightmare.domain.SearchFilter;
import com.searchnightmare.domain.SearchResult;
import com.searchnightmare.engine.EngineRegistry;
import com.searchnightmare.engine.QueryResultCache;
import com.searchnightmare.engine.SearchEngineAdapter;
import com.searchnightmare.ingestion.IngestionPipelineService;
import com.searchnightmare.ingestion.SeedDeduplicationCache;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

@RestController
@RequestMapping("/api")
public class SearchController {

    private final EngineRegistry registry;
    private final IngestionPipelineService ingestionService;
    private final SeedDeduplicationCache seedCache;
    private final QueryResultCache queryCache;

    public SearchController(EngineRegistry registry,
                            IngestionPipelineService ingestionService,
                            SeedDeduplicationCache seedCache,
                            QueryResultCache queryCache) {
        this.registry = registry;
        this.ingestionService = ingestionService;
        this.seedCache = seedCache;
        this.queryCache = queryCache;
    }

    @GetMapping("/engines")
    public Map<String, Object> listEngines() {
        return Map.of(
                "engines", registry.statuses(),
                "rabbitmqAvailable", ingestionService.isRabbitMqAvailable(),
                "valkeyAvailable", seedCache.isValkeyAvailable(),
                "cacheTierMode", seedCache.tierMode()
        );
    }

    @PostMapping("/search/{engineId}")
    public ResponseEntity<?> search(
            @PathVariable String engineId,
            @RequestParam(defaultValue = "false") boolean useCache,
            @RequestBody SearchFilter filter) {
        try {
            SearchEngineAdapter adapter = registry.getById(engineId);
            if (!adapter.isAvailable()) {
                return ResponseEntity.status(503).body(Map.of(
                        "error", "Engine '" + engineId + "' is offline. Start its Docker Compose profile first."));
            }
            if (useCache && !filter.includeExplain()) {
                long t0 = System.nanoTime();
                QueryResultCache.CachedLookup cached = queryCache.get(engineId, filter);
                if (cached != null) {
                    double hitMs = Math.round(((System.nanoTime() - t0) / 1_000_000.0) * 100.0) / 100.0;
                    SearchResult orig = cached.result();
                    return ResponseEntity.ok(new SearchResult(
                            orig.engineId(),
                            orig.engineName() + " [CACHE HIT: " + cached.tier() + "]",
                            orig.rows(),
                            orig.totalMatches(),
                            orig.exactTotal(),
                            hitMs,
                            orig.aggregates(),
                            "-- Served from " + cached.tier() + " (orig DB latency: " + String.format("%.1f", orig.queryTimeMs()) + " ms)\n" + orig.executedQuery(),
                            orig.explainPlan()
                    ));
                }
            }
            SearchResult res = adapter.search(filter);
            if (useCache && !filter.includeExplain()) {
                queryCache.put(engineId, filter, res);
            }
            return ResponseEntity.ok(res);
        } catch (Exception e) {
            return ResponseEntity.status(500).body(Map.of("error", e.getMessage()));
        }
    }

    public record RaceEntry(
            String engineId,
            String engineName,
            String category,
            String matchSemantics,
            boolean success,
            double queryTimeMs,
            long totalMatches,
            boolean exactTotal,
            SearchResult.AggregateStats aggregates,
            String executedQuery,
            String error
    ) {}

    @PostMapping("/search/race")
    public List<RaceEntry> raceAcrossOnlineEngines(@RequestBody SearchFilter filter) throws Exception {
        List<SearchEngineAdapter> online = registry.all().stream()
                .filter(SearchEngineAdapter::isAvailable)
                .toList();

        List<RaceEntry> entries = new ArrayList<>();
        try (ExecutorService exec = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<RaceEntry>> futures = online.stream()
                    .map(adapter -> exec.submit(() -> {
                        try {
                            SearchFilter adaptedFilter = new SearchFilter(
                                    filter.analysisId(), filter.keyword(), filter.seedTerm(), filter.categoryPath(),
                                    filter.brand(), filter.geoTarget(), filter.campaignTag(), filter.landingUrl(),
                                    filter.adSnippet(), filter.sortBy(), filter.sortDir(),
                                    Math.min(50, Math.max(10, filter.safeLimit())), 0,
                                    true, adapter.supportsAggregates(), false
                            );
                            SearchResult res = adapter.search(adaptedFilter);
                            return new RaceEntry(
                                    adapter.type().id(), adapter.type().displayName(), adapter.type().category(),
                                    adapter.type().matchSemantics(), true,
                                    Math.round(res.queryTimeMs() * 100.0) / 100.0,
                                    res.totalMatches(), res.exactTotal(), res.aggregates(),
                                    res.executedQuery(), null
                            );
                        } catch (Exception e) {
                            return new RaceEntry(
                                    adapter.type().id(), adapter.type().displayName(), adapter.type().category(),
                                    adapter.type().matchSemantics(), false,
                                    0, -1, false, null, null, e.getMessage()
                            );
                        }
                    }))
                    .toList();

            for (Future<RaceEntry> f : futures) {
                entries.add(f.get());
            }
        }
        entries.sort(Comparator.comparing((RaceEntry r) -> !r.success())
                .thenComparingDouble(RaceEntry::queryTimeMs));
        return entries;
    }

    @PostMapping(value = "/search/{engineId}/export", produces = "text/csv")
    public ResponseEntity<StreamingResponseBody> exportCsv(
            @PathVariable String engineId,
            @RequestParam(defaultValue = "100000") int maxRows,
            @RequestBody SearchFilter filter) {
        SearchEngineAdapter adapter = registry.getById(engineId);
        int capped = Math.max(1, Math.min(maxRows, 250_000));

        StreamingResponseBody body = outputStream -> {
            try (BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(outputStream, StandardCharsets.UTF_8))) {
                adapter.streamCsvExport(filter, writer, capped);
            } catch (Exception e) {
                throw new RuntimeException("CSV export failed: " + e.getMessage(), e);
            }
        };

        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"search-nightmare-" + engineId + ".csv\"")
                .contentType(MediaType.parseMediaType("text/csv; charset=utf-8"))
                .body(body);
    }
}
