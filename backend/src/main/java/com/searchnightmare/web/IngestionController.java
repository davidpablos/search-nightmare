package com.searchnightmare.web;

import com.searchnightmare.ingestion.IngestionModels.IngestionJobRequest;
import com.searchnightmare.ingestion.IngestionModels.JobSnapshot;
import com.searchnightmare.ingestion.IngestionPipelineService;
import com.searchnightmare.ingestion.SeedDeduplicationCache;
import com.searchnightmare.mockapi.MockGoogleAdsController;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/ingestion")
public class IngestionController {

    private final IngestionPipelineService pipelineService;
    private final MockGoogleAdsController mockAdsController;
    private final SeedDeduplicationCache seedCache;

    public IngestionController(IngestionPipelineService pipelineService,
                               MockGoogleAdsController mockAdsController,
                               SeedDeduplicationCache seedCache) {
        this.pipelineService = pipelineService;
        this.mockAdsController = mockAdsController;
        this.seedCache = seedCache;
    }

    @GetMapping("/status")
    public Map<String, Object> status() {
        return Map.of(
                "rabbitmqAvailable", pipelineService.isRabbitMqAvailable(),
                "valkeyAvailable", seedCache.isValkeyAvailable(),
                "cacheTierMode", seedCache.tierMode(),
                "cacheEntries", pipelineService.getCacheSize(),
                "mockApiTotalCalls", mockAdsController.getTotalApiCalls(),
                "mockApiTotal429s", mockAdsController.getTotal429Responses()
        );
    }

    @PostMapping("/jobs")
    public ResponseEntity<?> startJob(@RequestBody IngestionJobRequest request) {
        try {
            return ResponseEntity.ok(pipelineService.startJob(request));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @GetMapping("/jobs")
    public List<JobSnapshot> listJobs() {
        return pipelineService.listJobs();
    }

    @GetMapping("/jobs/{jobId}")
    public ResponseEntity<?> getJob(@PathVariable String jobId) {
        try {
            return ResponseEntity.ok(pipelineService.getJob(jobId));
        } catch (Exception e) {
            return ResponseEntity.notFound().build();
        }
    }

    @GetMapping(value = "/jobs/{jobId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamEvents(@PathVariable String jobId) {
        return pipelineService.subscribe(jobId);
    }

    @PostMapping("/cache/clear")
    public Map<String, Object> clearCache() {
        pipelineService.clearCache();
        return Map.of("cleared", true, "cacheEntries", pipelineService.getCacheSize());
    }
}
