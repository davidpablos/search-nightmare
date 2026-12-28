package com.searchnightmare.mockapi;

import com.searchnightmare.config.NightmareProperties;
import com.searchnightmare.domain.KeywordRecord;
import com.searchnightmare.generator.MarketingDatasetGenerator;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Simulated Google Ads Keyword Planner API.
 * Enforces max batch size (100 seeds), introduces realistic latency on Virtual Threads,
 * and injects configurable HTTP 429 Too Many Requests responses to test worker resilience.
 */
@RestController
@RequestMapping("/mock-ads-api/v1")
public class MockGoogleAdsController {

    private final MarketingDatasetGenerator generator;
    private final NightmareProperties properties;
    private final AtomicLong totalApiCalls = new AtomicLong();
    private final AtomicLong total429Responses = new AtomicLong();
    private final AtomicLong idSequence = new AtomicLong(100_000_000L);

    public MockGoogleAdsController(MarketingDatasetGenerator generator, NightmareProperties properties) {
        this.generator = generator;
        this.properties = properties;
    }

    public record KeywordIdeasRequest(
            int analysisId,
            List<String> seeds,
            int variantsPerSeed,
            Integer simulatedLatencyMs,
            Integer rateLimit429Pct
    ) {}

    public record KeywordIdeasResponse(
            int analysisId,
            int seedsProcessed,
            int totalGenerated,
            long processingMs,
            List<KeywordRecord> results
    ) {}

    @PostMapping("/keywords:generate")
    public ResponseEntity<?> generateKeywordIdeas(@RequestBody KeywordIdeasRequest request) {
        long start = System.nanoTime();
        totalApiCalls.incrementAndGet();

        int maxBatch = properties.getMockApi().getMaxSeedsPerBatch();
        if (request.seeds() == null || request.seeds().isEmpty()) {
            return ResponseEntity.badRequest().body("seeds must not be empty");
        }
        if (request.seeds().size() > maxBatch) {
            return ResponseEntity.badRequest().body(
                    "Google Ads API limit exceeded: max " + maxBatch + " seeds per request (got " + request.seeds().size() + ")");
        }

        int latencyMs = request.simulatedLatencyMs() != null
                ? Math.max(0, Math.min(request.simulatedLatencyMs(), 2000))
                : properties.getMockApi().getDefaultLatencyMs();

        if (latencyMs > 0) {
            int jitter = Math.max(1, latencyMs / 3);
            int actualSleep = Math.max(1, latencyMs - jitter + ThreadLocalRandom.current().nextInt(jitter * 2));
            try {
                Thread.sleep(actualSleep);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body("Interrupted");
            }
        }

        int rateLimitPct = request.rateLimit429Pct() != null
                ? Math.max(0, Math.min(request.rateLimit429Pct(), 80))
                : properties.getMockApi().getDefaultRateLimit429Pct();

        if (rateLimitPct > 0 && ThreadLocalRandom.current().nextInt(100) < rateLimitPct) {
            total429Responses.incrementAndGet();
            HttpHeaders headers = new HttpHeaders();
            headers.add("Retry-After", "1");
            return new ResponseEntity<>("RESOURCE_EXHAUSTED: Simulated Google Ads API quota limit", headers, HttpStatus.TOO_MANY_REQUESTS);
        }

        int variants = Math.max(1, Math.min(request.variantsPerSeed(), 500));
        List<KeywordRecord> records = generator.expandSeeds(request.analysisId(), request.seeds(), variants, idSequence);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;

        return ResponseEntity.ok(new KeywordIdeasResponse(
                request.analysisId(),
                request.seeds().size(),
                records.size(),
                elapsedMs,
                records
        ));
    }

    public long getTotalApiCalls() { return totalApiCalls.get(); }
    public long getTotal429Responses() { return total429Responses.get(); }
}
