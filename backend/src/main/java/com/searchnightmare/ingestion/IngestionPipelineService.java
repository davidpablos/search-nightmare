package com.searchnightmare.ingestion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.searchnightmare.config.NightmareProperties;
import com.searchnightmare.domain.KeywordRecord;
import com.searchnightmare.engine.EngineRegistry;
import com.searchnightmare.engine.SearchEngineAdapter;
import com.searchnightmare.generator.MarketingDatasetGenerator;
import com.searchnightmare.ingestion.IngestionModels.*;
import com.searchnightmare.mockapi.MockGoogleAdsController;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * End-to-end production-style ingestion orchestrator:
 * 1. Seed deduplication + 30-day cache resolution
 * 2. Fixed-size batching (<=100 seeds/msg, matching Google Ads API limits)
 * 3. RabbitMQ durable queue + Dead Letter Queue (with automatic graceful fallback if broker is stopped)
 * 4. Java 21 Virtual Thread worker pool + Token Bucket rate limiter + Exponential Backoff on HTTP 429
 * 5. Micro-batch write buffering (never row-by-row inserts) into target engine native bulk APIs
 * 6. Optional deferred index creation after bulk load
 * 7. Real-time Server-Sent Events (SSE) telemetry stream
 */
@Service
public class IngestionPipelineService {

    private static final Logger log = LoggerFactory.getLogger(IngestionPipelineService.class);
    private static final int WRITE_BUFFER_FLUSH_SIZE = 15_000;
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    private final MarketingDatasetGenerator generator;
    private final SeedDeduplicationCache seedCache;
    private final EngineRegistry engineRegistry;
    private final NightmareProperties properties;
    private final RabbitTemplate rabbitTemplate;
    private final RabbitAdmin rabbitAdmin;
    private final ConnectionFactory rabbitConnectionFactory;
    private final Jackson2JsonMessageConverter messageConverter;
    private final ObjectMapper mapper;
    private final HttpClient httpClient;

    private final Map<String, MutableJobState> jobs = new ConcurrentHashMap<>();
    private final Deque<String> jobOrder = new ConcurrentLinkedDeque<>();
    private final Map<String, CopyOnWriteArrayList<SseEmitter>> emitters = new ConcurrentHashMap<>();

    public IngestionPipelineService(MarketingDatasetGenerator generator,
                                    SeedDeduplicationCache seedCache,
                                    EngineRegistry engineRegistry,
                                    NightmareProperties properties,
                                    RabbitTemplate rabbitTemplate,
                                    RabbitAdmin rabbitAdmin,
                                    ConnectionFactory rabbitConnectionFactory,
                                    Jackson2JsonMessageConverter messageConverter,
                                    ObjectMapper mapper) {
        this.generator = generator;
        this.seedCache = seedCache;
        this.engineRegistry = engineRegistry;
        this.properties = properties;
        this.rabbitTemplate = rabbitTemplate;
        this.rabbitAdmin = rabbitAdmin;
        this.rabbitConnectionFactory = rabbitConnectionFactory;
        this.messageConverter = messageConverter;
        this.mapper = mapper;
        this.httpClient = HttpClient.newBuilder()
                .executor(Executors.newVirtualThreadPerTaskExecutor())
                .connectTimeout(Duration.ofSeconds(5))
                .build();
    }

    public boolean isRabbitMqAvailable() {
        try (Connection conn = rabbitConnectionFactory.createConnection()) {
            return conn.isOpen();
        } catch (Exception e) {
            return false;
        }
    }

    public JobSnapshot startJob(IngestionJobRequest request) {
        String jobId = "job-" + UUID.randomUUID().toString().substring(0, 8);
        List<String> targetIds = (request.targetEngines() == null || request.targetEngines().isEmpty())
                ? List.of("postgres")
                : request.targetEngines();

        List<SearchEngineAdapter> adapters = new ArrayList<>();
        for (String id : targetIds) {
            SearchEngineAdapter adapter = engineRegistry.getById(id);
            if (!adapter.isAvailable()) {
                throw new IllegalStateException("Target engine '" + id + "' is currently offline. Start its Docker profile first.");
            }
            adapters.add(adapter);
        }

        boolean rabbitUp = isRabbitMqAvailable();
        MutableJobState state = new MutableJobState(
                jobId,
                request.analysisId() > 0 ? request.analysisId() : ThreadLocalRandom.current().nextInt(10, 999),
                rabbitUp ? "RabbitMQ AMQP" : "In-Memory VirtualQueue (RabbitMQ offline)",
                targetIds,
                request.safeBatchSize()
        );
        jobs.put(jobId, state);
        jobOrder.addFirst(jobId);

        Thread.ofVirtual().name("ingestion-orchestrator-" + jobId).start(() ->
                executePipeline(state, request, adapters, rabbitUp));

        return state.snapshot();
    }

    public List<JobSnapshot> listJobs() {
        return jobOrder.stream()
                .map(jobs::get)
                .filter(Objects::nonNull)
                .map(MutableJobState::snapshot)
                .toList();
    }

    public JobSnapshot getJob(String jobId) {
        MutableJobState st = jobs.get(jobId);
        if (st == null) throw new NoSuchElementException("Job not found: " + jobId);
        return st.snapshot();
    }

    public SseEmitter subscribe(String jobId) {
        SseEmitter emitter = new SseEmitter(Duration.ofMinutes(15).toMillis());
        emitters.computeIfAbsent(jobId, k -> new CopyOnWriteArrayList<>()).add(emitter);
        Runnable cleanup = () -> {
            List<SseEmitter> list = emitters.get(jobId);
            if (list != null) list.remove(emitter);
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(e -> cleanup.run());

        MutableJobState state = jobs.get(jobId);
        if (state != null) {
            try {
                emitter.send(SseEmitter.event().name("snapshot").data(state.snapshot()));
            } catch (Exception ignored) {
                cleanup.run();
            }
        }
        return emitter;
    }

    public long getCacheSize() {
        return seedCache.size();
    }

    public void clearCache() {
        seedCache.clear();
    }

    private void executePipeline(MutableJobState state, IngestionJobRequest req,
                                 List<SearchEngineAdapter> adapters, boolean useRabbit) {
        long jobStartNanos = System.nanoTime();
        try {
            state.status = JobStatus.SPLITTING;
            state.addEvent("Starting ingestion job for analysis_id=" + state.analysisId + " -> " + state.targetEngines);
            broadcast(state);

            // 1. Prepare partitions/collections on target engines
            for (SearchEngineAdapter adapter : adapters) {
                adapter.ensureAnalysisPartition(state.analysisId);
            }

            // 2. Build raw seed list & deduplicate
            List<String> rawSeeds;
            if (req.customSeeds() != null && !req.customSeeds().isEmpty()) {
                rawSeeds = req.customSeeds().stream()
                        .filter(s -> s != null && !s.isBlank())
                        .map(String::trim)
                        .toList();
            } else {
                String preset = (req.preset() == null || req.preset().isBlank()) ? "all" : req.preset();
                rawSeeds = generator.sampleSeedList(preset, req.safeTotalSeeds());
            }
            state.totalSeedsInput = rawSeeds.size();

            LinkedHashSet<String> uniqueSet = new LinkedHashSet<>();
            for (String s : rawSeeds) {
                uniqueSet.add(s.toLowerCase(Locale.ROOT));
            }
            state.uniqueSeeds = uniqueSet.size();

            // 3. Check 30-day deduplication cache
            List<String> seedsToFetch = new ArrayList<>();
            List<KeywordRecord> writeBuffer = new ArrayList<>(WRITE_BUFFER_FLUSH_SIZE);
            Object bufferLock = new Object();
            int variants = req.safeVariantsPerSeed();

            for (String seed : uniqueSet) {
                List<KeywordRecord> cached = req.useCache() ? seedCache.get(seed, variants) : null;
                if (cached != null) {
                    state.cacheHitSeeds.incrementAndGet();
                    List<KeywordRecord> retagged = retagAnalysisId(cached, state.analysisId);
                    state.rowsFromCache.addAndGet(retagged.size());
                    addToBufferAndMaybeFlush(writeBuffer, bufferLock, retagged, state, adapters, false);
                } else {
                    seedsToFetch.add(seed);
                }
            }
            state.seedsToFetch = seedsToFetch.size();

            if (state.cacheHitSeeds.get() > 0) {
                state.addEvent("Cache resolved " + state.cacheHitSeeds.get() + "/" + state.uniqueSeeds +
                        " seeds (" + state.rowsFromCache.get() + " rows, 0 API calls)");
            }

            // 4. Chunk remaining seeds into batches (max 100 seeds/msg, like Google Ads API)
            int batchSize = req.safeBatchSize();
            List<SeedBatchMessage> batches = new ArrayList<>();
            int totalBatches = (int) Math.ceil(seedsToFetch.size() / (double) batchSize);
            for (int i = 0; i < seedsToFetch.size(); i += batchSize) {
                int batchNum = (i / batchSize) + 1;
                List<String> slice = List.copyOf(seedsToFetch.subList(i, Math.min(seedsToFetch.size(), i + batchSize)));
                batches.add(new SeedBatchMessage(
                        state.jobId, state.analysisId, batchNum, totalBatches, slice,
                        variants, req.simulatedLatencyMs(), req.rateLimit429Pct()
                ));
            }
            state.totalBatches = batches.size();
            state.status = JobStatus.INGESTING;
            state.addEvent("Enqueuing " + batches.size() + " batches (" + batchSize + " seeds/msg) via " + state.transportMode);
            broadcast(state);

            // 5. Transport & Virtual Thread Worker Pool
            TokenBucketRateLimiter rateLimiter = new TokenBucketRateLimiter(req.safeMaxApiQps());
            if (!batches.isEmpty()) {
                if (useRabbit) {
                    runWithRabbitMq(state, batches, req, adapters, rateLimiter, writeBuffer, bufferLock);
                } else {
                    runWithInMemoryQueue(state, batches, req, adapters, rateLimiter, writeBuffer, bufferLock);
                }
            }

            // 6. Final buffer flush
            addToBufferAndMaybeFlush(writeBuffer, bufferLock, List.of(), state, adapters, true);

            // 7. Optional deferred index build
            if (req.buildIndexesAfterLoad()) {
                state.status = JobStatus.INDEXING;
                state.addEvent("Building/refreshing search indexes on " + state.targetEngines + "...");
                broadcast(state);
                long idxStart = System.nanoTime();
                for (SearchEngineAdapter adapter : adapters) {
                    adapter.buildIndexes();
                }
                state.indexBuildDurationMs.set((System.nanoTime() - idxStart) / 1_000_000L);
                state.addEvent("Index build finished in " + state.indexBuildDurationMs.get() + " ms");
            }

            state.totalDurationMs.set((System.nanoTime() - jobStartNanos) / 1_000_000L);
            state.status = JobStatus.COMPLETED;
            state.finishedAt = Instant.now();
            state.addEvent("Job COMPLETED: " + state.rowsIngested.get() + " rows ingested in " +
                    String.format(Locale.US, "%.2f", state.totalDurationMs.get() / 1000.0) + "s");
            broadcast(state);
            completeEmitters(state.jobId);
        } catch (Exception e) {
            log.error("Ingestion job {} failed", state.jobId, e);
            state.status = JobStatus.FAILED;
            state.errorMessage = e.getMessage();
            state.finishedAt = Instant.now();
            state.totalDurationMs.set((System.nanoTime() - jobStartNanos) / 1_000_000L);
            state.addEvent("FAILED: " + e.getMessage());
            broadcast(state);
            completeEmitters(state.jobId);
        }
    }

    private void runWithRabbitMq(MutableJobState state, List<SeedBatchMessage> batches, IngestionJobRequest req,
                                 List<SearchEngineAdapter> adapters, TokenBucketRateLimiter rateLimiter,
                                 List<KeywordRecord> writeBuffer, Object bufferLock) throws Exception {
        rabbitAdmin.initialize();
        rabbitAdmin.purgeQueue(RabbitIngestionConfig.BATCH_QUEUE, false);

        for (SeedBatchMessage batch : batches) {
            rabbitTemplate.convertAndSend(RabbitIngestionConfig.EXCHANGE, RabbitIngestionConfig.BATCH_ROUTING_KEY, batch);
        }
        state.addEvent("Published " + batches.size() + " messages to RabbitMQ queue '" + RabbitIngestionConfig.BATCH_QUEUE + "'");
        broadcast(state);

        int workers = req.safeWorkerConcurrency();
        CountDownLatch latch = new CountDownLatch(batches.size());
        AtomicInteger remaining = new AtomicInteger(batches.size());

        try (ExecutorService exec = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> futures = new ArrayList<>();
            for (int w = 0; w < workers; w++) {
                futures.add(exec.submit(() -> {
                    try (Connection conn = rabbitConnectionFactory.createConnection();
                         Channel channel = conn.createChannel(false)) {
                        channel.basicQos(1);
                        while (remaining.get() > 0 && !Thread.currentThread().isInterrupted()) {
                            var resp = channel.basicGet(RabbitIngestionConfig.BATCH_QUEUE, false);
                            if (resp == null) {
                                if (remaining.get() <= 0) break;
                                Thread.sleep(25);
                                continue;
                            }
                            long tag = resp.getEnvelope().getDeliveryTag();
                            try {
                                Message springMsg = new Message(resp.getBody(),
                                        org.springframework.amqp.core.MessagePropertiesBuilder.newInstance()
                                                .setContentType("application/json").build());
                                SeedBatchMessage batch = mapper.readValue(springMsg.getBody(), SeedBatchMessage.class);
                                boolean ok = processBatchWithRetry(batch, state, req, adapters, rateLimiter, writeBuffer, bufferLock);
                                if (ok) {
                                    channel.basicAck(tag, false);
                                } else {
                                    // Reject without requeue -> routes to RabbitMQ Dead Letter Queue!
                                    channel.basicNack(tag, false, false);
                                    state.dlqBatches.incrementAndGet();
                                }
                            } catch (Exception ex) {
                                channel.basicNack(tag, false, false);
                                state.dlqBatches.incrementAndGet();
                                state.addEvent("Batch routed to DLQ: " + ex.getMessage());
                            } finally {
                                state.completedBatches.incrementAndGet();
                                remaining.decrementAndGet();
                                latch.countDown();
                                broadcastThrottled(state);
                            }
                        }
                    } catch (Exception e) {
                        log.warn("RabbitMQ worker error", e);
                    }
                }));
            }
            latch.await(15, TimeUnit.MINUTES);
            for (Future<?> f : futures) {
                f.cancel(true);
            }
        }
    }

    private void runWithInMemoryQueue(MutableJobState state, List<SeedBatchMessage> batches, IngestionJobRequest req,
                                      List<SearchEngineAdapter> adapters, TokenBucketRateLimiter rateLimiter,
                                      List<KeywordRecord> writeBuffer, Object bufferLock) throws Exception {
        BlockingQueue<SeedBatchMessage> queue = new LinkedBlockingQueue<>(batches);
        int workers = req.safeWorkerConcurrency();
        CountDownLatch latch = new CountDownLatch(batches.size());

        try (ExecutorService exec = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int w = 0; w < workers; w++) {
                exec.submit(() -> {
                    SeedBatchMessage batch;
                    while ((batch = queue.poll()) != null) {
                        try {
                            boolean ok = processBatchWithRetry(batch, state, req, adapters, rateLimiter, writeBuffer, bufferLock);
                            if (!ok) state.dlqBatches.incrementAndGet();
                        } finally {
                            state.completedBatches.incrementAndGet();
                            latch.countDown();
                            broadcastThrottled(state);
                        }
                    }
                });
            }
            latch.await(15, TimeUnit.MINUTES);
        }
    }

    private boolean processBatchWithRetry(SeedBatchMessage batch, MutableJobState state, IngestionJobRequest req,
                                          List<SearchEngineAdapter> adapters, TokenBucketRateLimiter rateLimiter,
                                          List<KeywordRecord> writeBuffer, Object bufferLock) {
        int maxAttempts = 5;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                rateLimiter.acquire();
                long apiStart = System.nanoTime();
                state.apiCallsMade.incrementAndGet();

                MockGoogleAdsController.KeywordIdeasRequest payload = new MockGoogleAdsController.KeywordIdeasRequest(
                        batch.analysisId(),
                        batch.seeds(),
                        batch.variantsPerSeed(),
                        batch.simulatedLatencyMs(),
                        batch.rateLimit429Pct()
                );

                HttpRequest httpReq = HttpRequest.newBuilder()
                        .uri(URI.create(properties.getMockApi().getBaseUrl() + "/mock-ads-api/v1/keywords:generate"))
                        .timeout(Duration.ofSeconds(30))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(payload), StandardCharsets.UTF_8))
                        .build();

                HttpResponse<String> response = httpClient.send(httpReq, HttpResponse.BodyHandlers.ofString());
                state.apiDurationMs.addAndGet((System.nanoTime() - apiStart) / 1_000_000L);

                if (response.statusCode() == 429 || response.statusCode() == 503) {
                    state.retried429Count.incrementAndGet();
                    long backoffMs = (long) (150 * Math.pow(2, attempt - 1)) + ThreadLocalRandom.current().nextInt(120);
                    if (attempt == 1 || attempt == maxAttempts) {
                        state.addEvent("HTTP 429 on batch #" + batch.batchNumber() + " (attempt " + attempt + "/" + maxAttempts + ", backoff " + backoffMs + "ms)");
                    }
                    Thread.sleep(backoffMs);
                    continue;
                }

                if (response.statusCode() != 200) {
                    state.addEvent("Batch #" + batch.batchNumber() + " HTTP " + response.statusCode() + " -> DLQ");
                    return false;
                }

                MockGoogleAdsController.KeywordIdeasResponse body = mapper.readValue(
                        response.body(), MockGoogleAdsController.KeywordIdeasResponse.class);
                List<KeywordRecord> rows = body.results();
                state.rowsFromApi.addAndGet(rows.size());

                // Populate 30-day deduplication cache per seed
                if (req.useCache() && !rows.isEmpty()) {
                    Map<String, List<KeywordRecord>> bySeed = new HashMap<>();
                    for (KeywordRecord r : rows) {
                        bySeed.computeIfAbsent(r.seedTerm(), k -> new ArrayList<>()).add(r);
                    }
                    bySeed.forEach((seed, list) -> seedCache.put(seed, batch.variantsPerSeed(), list));
                }

                addToBufferAndMaybeFlush(writeBuffer, bufferLock, rows, state, adapters, false);
                return true;
            } catch (Exception e) {
                if (attempt == maxAttempts) {
                    state.addEvent("Batch #" + batch.batchNumber() + " exhausted retries -> DLQ (" + e.getMessage() + ")");
                    return false;
                }
                try {
                    Thread.sleep(200L * attempt);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return false;
    }

    private void addToBufferAndMaybeFlush(List<KeywordRecord> buffer, Object lock, List<KeywordRecord> incoming,
                                          MutableJobState state, List<SearchEngineAdapter> adapters, boolean force) throws Exception {
        List<KeywordRecord> toFlush = null;
        synchronized (lock) {
            if (!incoming.isEmpty()) {
                buffer.addAll(incoming);
            }
            if ((force && !buffer.isEmpty()) || buffer.size() >= WRITE_BUFFER_FLUSH_SIZE) {
                toFlush = new ArrayList<>(buffer);
                buffer.clear();
            }
        }
        if (toFlush != null) {
            long writeStart = System.nanoTime();
            for (SearchEngineAdapter adapter : adapters) {
                adapter.ingestBatch(state.analysisId, toFlush);
            }
            state.dbWriteDurationMs.addAndGet((System.nanoTime() - writeStart) / 1_000_000L);
            state.rowsIngested.addAndGet(toFlush.size());
            state.flushCount.incrementAndGet();
            broadcastThrottled(state);
        }
    }

    private static List<KeywordRecord> retagAnalysisId(List<KeywordRecord> cached, int analysisId) {
        List<KeywordRecord> out = new ArrayList<>(cached.size());
        long baseId = System.nanoTime();
        for (int i = 0; i < cached.size(); i++) {
            KeywordRecord r = cached.get(i);
            out.add(new KeywordRecord(
                    baseId + i, analysisId, r.keyword(), r.seedTerm(), r.categoryPath(), r.brand(),
                    r.geoTarget(), r.campaignTag(), r.landingUrl(), r.adSnippet(),
                    r.searchVolume(), r.cpcCents(), r.competition(), r.estimatedClicks()
            ));
        }
        return out;
    }

    private void broadcastThrottled(MutableJobState state) {
        long now = System.currentTimeMillis();
        if (now - state.lastBroadcastMs.get() >= 180) {
            state.lastBroadcastMs.set(now);
            broadcast(state);
        }
    }

    private void broadcast(MutableJobState state) {
        List<SseEmitter> list = emitters.get(state.jobId);
        if (list == null || list.isEmpty()) return;
        JobSnapshot snap = state.snapshot();
        for (SseEmitter emitter : list) {
            try {
                emitter.send(SseEmitter.event().name("snapshot").data(snap));
            } catch (Exception e) {
                list.remove(emitter);
            }
        }
    }

    private void completeEmitters(String jobId) {
        List<SseEmitter> list = emitters.remove(jobId);
        if (list != null) {
            for (SseEmitter e : list) {
                try { e.complete(); } catch (Exception ignored) {}
            }
        }
    }

    private static final class MutableJobState {
        final String jobId;
        final int analysisId;
        final String transportMode;
        final List<String> targetEngines;
        final int batchSize;
        final Instant startedAt = Instant.now();
        final long startNanos = System.nanoTime();

        volatile JobStatus status = JobStatus.QUEUED;
        volatile Instant finishedAt;
        volatile String errorMessage;
        volatile int totalSeedsInput;
        volatile int uniqueSeeds;
        volatile int seedsToFetch;
        volatile int totalBatches;

        final AtomicInteger cacheHitSeeds = new AtomicInteger();
        final AtomicInteger completedBatches = new AtomicInteger();
        final AtomicInteger retried429Count = new AtomicInteger();
        final AtomicInteger dlqBatches = new AtomicInteger();
        final AtomicLong rowsIngested = new AtomicLong();
        final AtomicLong rowsFromCache = new AtomicLong();
        final AtomicLong rowsFromApi = new AtomicLong();
        final AtomicLong apiCallsMade = new AtomicLong();
        final AtomicLong flushCount = new AtomicLong();
        final AtomicLong apiDurationMs = new AtomicLong();
        final AtomicLong dbWriteDurationMs = new AtomicLong();
        final AtomicLong indexBuildDurationMs = new AtomicLong();
        final AtomicLong totalDurationMs = new AtomicLong();
        final AtomicLong lastBroadcastMs = new AtomicLong();
        final ConcurrentLinkedDeque<String> recentEvents = new ConcurrentLinkedDeque<>();

        MutableJobState(String jobId, int analysisId, String transportMode, List<String> targetEngines, int batchSize) {
            this.jobId = jobId;
            this.analysisId = analysisId;
            this.transportMode = transportMode;
            this.targetEngines = targetEngines;
            this.batchSize = batchSize;
        }

        void addEvent(String msg) {
            recentEvents.addFirst("[" + TIME_FMT.format(Instant.now()) + "] " + msg);
            while (recentEvents.size() > 25) {
                recentEvents.pollLast();
            }
        }

        JobSnapshot snapshot() {
            long elapsedMs = finishedAt != null ? totalDurationMs.get() : (System.nanoTime() - startNanos) / 1_000_000L;
            double rps = elapsedMs > 50 ? (rowsIngested.get() * 1000.0) / elapsedMs : 0.0;
            double progress;
            if (status == JobStatus.COMPLETED) {
                progress = 100.0;
            } else if (totalBatches > 0) {
                progress = Math.min(95.0, (completedBatches.get() * 90.0) / totalBatches);
            } else if (status == JobStatus.INDEXING) {
                progress = 95.0;
            } else {
                progress = 5.0;
            }
            return new JobSnapshot(
                    jobId, analysisId, status, transportMode, targetEngines,
                    totalSeedsInput, uniqueSeeds, cacheHitSeeds.get(), seedsToFetch,
                    batchSize, totalBatches, completedBatches.get(), retried429Count.get(), dlqBatches.get(),
                    rowsIngested.get(), rowsFromCache.get(), rowsFromApi.get(),
                    apiCallsMade.get(), flushCount.get(), Math.round(rps * 10.0) / 10.0,
                    apiDurationMs.get(), dbWriteDurationMs.get(), indexBuildDurationMs.get(), elapsedMs,
                    Math.round(progress * 10.0) / 10.0, startedAt, finishedAt, errorMessage,
                    new ArrayList<>(recentEvents)
            );
        }
    }
}
