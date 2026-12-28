# Search Nightmare — Backend (`backend/`)

Independent **Java 21 + Spring Boot 3.4** backend module implementing:

1. **Deterministic Zipfian Marketing Dataset Generator** simulating combinatorial Google Ads Keyword Planner expansions across **8 text columns + 4 numeric metrics**.
2. **Mock Google Ads Keyword Planner API** (`/mock-ads-api/v1/keywords:generate`) enforcing the real 100-seed batch ceiling with configurable latency and simulated `429 Too Many Requests` errors.
3. **Production-Grade Asynchronous Ingestion Pipeline**:
   - Input deduplication + **two-tier cache (L1 Caffeine + L2 Valkey/Redis, 30-day TTL)** to avoid redundant external API calls.
   - Fixed-size batch splitting (≤100 seeds/msg) published to **RabbitMQ 4** (`ingestion.batches.queue`) with a **Dead Letter Queue** (`ingestion.dlq`).
   - **Java 21 Virtual Thread** worker pool with a **Token Bucket Rate Limiter** and **Exponential Backoff + Jitter** on `429`/`503` responses.
   - **In-memory micro-batching** (15,000-row flushes) into each engine's fastest native bulk ingestion API (`COPY`, HTTP CSV streaming, `_bulk` NDJSON).
   - Real-time telemetry pushed via **Server-Sent Events (SSE)**.
4. **Unified Storage SPI (`SearchEngineAdapter`)** implemented by 6 competing engines:
   - `PostgresTrgmAdapter` — PostgreSQL 17, `LIST (analysis_id)` partitioning, `CopyManager`, parallel creation of 8 `GIN (gin_trgm_ops)` indexes.
   - `ParadeDbAdapter` — PostgreSQL + `pg_search` (Rust Tantivy BM25 index + `pdb.regex` substring matching).
   - `ClickHouseAdapter` — ClickHouse `MergeTree` with `LowCardinality(String)`, `ZSTD(3)` compression, and 8 `ngrambf_v1` skipping indexes.
   - `OpenSearchAdapter` — OpenSearch 2.18 using `wildcard` fields (internal case-insensitive trigram index) + single-round-trip aggregations.
   - `MeilisearchAdapter` — Meilisearch 1.12 with `containsFilter` enabled across all 8 text columns.
   - `DuckDbParquetAdapter` — Embedded DuckDB via JDBC querying ZSTD-compressed Parquet directly inside the JVM (zero external server).
5. **Reproducible Benchmark Harness** with headless CLI modes (`--benchmark`, `--generate-dataset`) and automatic JSON + Markdown report generation.

---

## Package Structure

```text
backend/src/main/java/com/searchnightmare/
├── SearchNightmareApplication.java   # Web + headless CLI entrypoint (--benchmark / --generate-dataset)
├── config/
│   └── NightmareProperties.java      # Typed configuration (@ConfigurationProperties)
├── domain/
│   ├── EngineType.java               # Metadata catalog for the 6 engines
│   ├── KeywordRecord.java            # Immutable 14-field record + RFC-4180 CSV serializer
│   ├── SearchFilter.java             # 8-column filter + whitelisted sort protection
│   └── SearchResult.java             # Rows, exact/estimated count, aggregates, SQL & EXPLAIN
├── generator/
│   └── MarketingDatasetGenerator.java # Deterministic Zipfian combinator (SplittableRandom)
├── mockapi/
│   └── MockGoogleAdsController.java  # Simulated Google Ads API (max 100 seeds, latency, 429s)
├── engine/
│   ├── SearchEngineAdapter.java      # Unified SPI contract for all 6 engines
│   ├── EngineRegistry.java           # Dynamic registry & live health checks
│   ├── QueryResultCache.java         # Two-tier L1/L2 cache (60s TTL) for interactive Explorer queries
│   ├── CsvRecordReader.java          # Streaming RFC-4180 CSV reader
│   ├── PostgresTrgmAdapter.java
│   ├── ParadeDbAdapter.java
│   ├── ClickHouseAdapter.java
│   ├── OpenSearchAdapter.java
│   ├── MeilisearchAdapter.java
│   └── DuckDbParquetAdapter.java
├── ingestion/
│   ├── RabbitIngestionConfig.java    # RabbitMQ exchanges, main queue & DLQ bindings
│   ├── SeedDeduplicationCache.java   # Distributed L1 Caffeine + L2 Valkey cache (30-day TTL)
│   ├── TokenBucketRateLimiter.java   # Global QPS quota control toward the external API
│   ├── IngestionModels.java          # Job request & live SSE snapshot DTOs
│   └── IngestionPipelineService.java # RabbitMQ + Virtual Threads + Micro-Batch Flusher orchestrator
├── benchmark/
│   ├── BenchmarkModels.java          # Structured JSON result schema
│   ├── BenchmarkQueryCatalog.java    # Canonical Q1–Q9 benchmark query catalog
│   ├── DockerStatsMonitor.java       # Background peak RAM sampler (docker stats / VmRSS)
│   └── BenchmarkRunnerService.java   # Execution, p50/p95 stats & Markdown report writer
└── web/
    ├── WebCorsConfig.java            # CORS configuration for the independent frontend module
    ├── SearchController.java         # /api/engines, /api/search/{engine}, /race, streaming /export CSV
    ├── IngestionController.java      # /api/ingestion/jobs, SSE /events, cache control
    └── BenchmarkController.java      # /api/benchmarks/latest, /runs, /run
```

---

## Running & Testing

No global Maven installation is required — the module bundles the official **Maven Wrapper (`./mvnw`)**:

```bash
cd backend

# Run unit & integration tests (generator, DuckDB all 9 queries, full pipeline with 429 retries + cache hit)
./mvnw test

# Start HTTP server on :8080 (requires Java 21)
./mvnw spring-boot:run

# Package executable fat JAR
./mvnw package -DskipTests
```

### Headless CLI Mode

The same fat JAR runs as a standalone CLI without starting Tomcat:

```bash
# Generate a deterministic 5-million-row CSV dataset
java -Xmx4g -jar target/search-nightmare-1.0.0.jar --generate-dataset --rows=5000000 --analyses=5

# Run benchmark against specific engines and merge into an existing run
java -Xmx4g -jar target/search-nightmare-1.0.0.jar \
  --benchmark \
  --engines=postgres,paradedb,clickhouse \
  --rows=5000000 \
  --warm=5 \
  --run-id=custom-5m \
  --merge
```

---

## REST & SSE API Reference

| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET` | `/api/engines` | Live health, loaded row counts, disk footprint (MB), RabbitMQ & Valkey status |
| `POST` | `/api/search/{engineId}?useCache=false` | 8-column text filtering, sorting, count, aggregates, executed query & optional `EXPLAIN` |
| `POST` | `/api/search/race` | Executes the current filter in parallel across **all** online engines |
| `POST` | `/api/search/{engineId}/export?maxRows=100000` | **Streaming CSV download** without buffering results in JVM heap |
| `GET` | `/api/ingestion/status` | RabbitMQ, Valkey, cache size & Mock API call/429 counters |
| `POST` | `/api/ingestion/jobs` | Starts an ingestion job (RabbitMQ + Virtual Threads + native bulk flusher) |
| `GET` | `/api/ingestion/jobs/{jobId}/events` | **SSE stream (`text/event-stream`)** pushing real-time progress, throughput & logs |
| `POST` | `/api/ingestion/cache/clear` | Clears the L1+L2 seed deduplication cache |
| `GET` | `/api/benchmarks/latest` | Latest saved benchmark suite (`latest.json`) |
| `GET` | `/api/benchmarks/runs` | All historical benchmark runs |
| `POST` | `/api/benchmarks/run` | Triggers an async benchmark run across selected engines |
| `POST` | `/mock-ads-api/v1/keywords:generate` | Simulated Google Ads API (max 100 seeds, configurable latency & 429 injection) |
