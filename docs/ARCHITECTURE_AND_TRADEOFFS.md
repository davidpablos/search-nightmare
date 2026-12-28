# Architecture, Engine Internals & Engineering Trade-Offs

This guide explains **how each component works under the hood** in `search-nightmare`, along with an honest breakdown of **pros, cons, and selection criteria** for all **6 storage engines**, the **asynchronous ingestion pipeline**, and the **two-tier caching strategy**.

---

## 1. Storage Engine Internals, Pros & Cons

Every engine stores the exact same schema (`id`, `analysis_id`, **8 filterable text columns**, and **4 numeric metrics**) and competes in isolated Docker containers capped at **6 GB RAM / 8 CPUs**.

### 1.1. ClickHouse 24.12 (`MergeTree` + `LowCardinality` + `ngrambf_v1`)
* **How it works under the hood:** **Columnar** disk layout where each column is stored independently with `ZSTD(3)` compression and dictionary encoding (`LowCardinality(String)`) for repetitive strings (`brand`, `geo_target`, `campaign_tag`). Rows are organized into 8,192-row granules; `ngrambf_v1` secondary skipping indexes build 3-gram Bloom filters per granule to skip entire blocks when a substring cannot exist. Aggregations (`COUNT`, `AVG`, `SUM`) read only the required columns using vectorized SIMD execution.
* **Pros:**
  * Extraordinary compression (**265.7 MB** for 5M rows — **20x smaller** than PostgreSQL `pg_trgm` and **74x smaller** than Meilisearch).
  * Blazing ingestion (**922k rows/s**, full load + 8 skipping indexes ready in **12.7 s**).
  * Scales almost linearly into tens or hundreds of millions of rows.
  * Native, consistently fast OLAP analytics without relying on warm query caches.
* **Cons:**
  * Not a transactional OLTP database (row-by-row `UPDATE`/`DELETE` is expensive; designed for bulk appends and partition drops).
  * Requires operating a **second database** alongside your primary OLTP PostgreSQL (users, billing, permissions).
  * On low-selectivity scans or deep `OFFSET 5000` pagination at 5M rows, trails B-Tree/BM25 engines (~240–370 ms).
* **When to choose it:** When historical volume is heading toward **20M–500M+ rows**, analytics dominate, or cloud disk/backup costs matter.

---

### 1.2. PostgreSQL + ParadeDB (`pg_search` BM25 / Rust Tantivy)
* **How it works under the hood:** Standard **PostgreSQL** extended with `pg_search`, embedding the Rust **Tantivy** search engine (Lucene-style inverted index) directly inside Postgres with full MVCC transactional consistency. Builds a single unified BM25 index across all 8 text columns + numeric fields. Our adapter uses `col @@@ pdb.regex('.*value.*')` for exact case-insensitive substring matching even across underscored campaign codes (`Q4_2026_SEM_Mobile`) and URLs.
* **Pros:**
  * **Single database** over the standard **PostgreSQL JDBC driver** (zero cross-DB sync pipelines, real ACID transactions).
  * **Undisputed king of interactive query latency at 5M rows:** **27.5 ms** on 3 columns, **47.0 ms** filtering **all 8 columns at once**, and **25.2 ms** exact `COUNT(*)`.
  * Builds its unified index **4.9x faster** (35.7 s vs 174 s) and takes **3.9x less index space** (790 MB vs 3.07 GB) than 8 `pg_trgm` GIN indexes.
  * Combines text filtering, `JOIN`s, and `AVG`/`SUM` analytics in standard SQL.
* **Cons:**
  * Heap storage remains row-oriented PostgreSQL (**3.01 GB** total disk at 5M rows, ~11x larger than ClickHouse).
  * Requires mindful tokenizer/operator choice (`pdb.regex` vs plain `@@@`) so underscored identifiers and URL substrings match identically to `ILIKE '%...%'`.
  * Younger ecosystem than built-in `pg_trgm` (requires ParadeDB image or extension install).
* **When to choose it:** The **best all-in-one choice** for Java/Spring + PostgreSQL teams between **1M and ~30–50M rows** where sub-50 ms interactive UI responsiveness is top priority.

---

### 1.3. Vanilla PostgreSQL 17 (`pg_trgm` GIN + Partitioning + `COPY`)
* **How it works under the hood:** The built-in `pg_trgm` extension splits text into 3-character trigrams (e.g., `"madrid"` → `"  m"`, `" ma"`, `"mad"`, `"adr"`, `"dri"`, `"rid"`, `"id "`) stored in 8 **GIN** inverted indexes. Multi-column `ILIKE` predicates intersect GIN bitmaps (`BitmapAnd`) and recheck candidate rows in the heap. Our adapter partitions by `analysis_id`, bulk-loads via native `COPY`, builds 4 GIN indexes concurrently across connections, and adds a composite `(search_volume DESC, id DESC)` B-Tree for Top-N queries.
* **Pros:**
  * **Zero third-party dependencies:** available out of the box on every managed Postgres (AWS RDS, Cloud SQL, Supabase, Neon).
  * Super fast on low-selectivity Top-N sorted queries (`Q5 = 14.3 ms`, `Q6 = 27.9 ms`, `Q9 = 41.2 ms`) thanks to the composite sort B-Tree.
  * Modest memory footprint (**2.45 GB** peak RAM at 5M rows).
* **Cons:**
  * **Slow index creation:** **174 seconds** (~3 minutes) to build 8 GIN indexes on 5M rows (and inserting rows with indexes already attached severely throttles write speed).
  * **Large index overhead:** **3.07 GB in indexes alone** (**5.37 GB** total disk for a 2.03 GB CSV).
  * **Heavy broad counts:** `COUNT(*)` over ~99k matches takes **520 ms** (874 ms cold) due to MVCC heap visibility checks.
  * **Blind spot under 3 characters:** 1–2 char substrings (`%ma%`) cannot leverage 3-gram indexes.
* **When to choose it:** When constrained to vanilla managed Postgres where installing ParadeDB or adding ClickHouse is off the table, and active partitions stay under ~2–5M rows.

---

### 1.4. DuckDB + Parquet (Embedded in JVM via JDBC)
* **How it works under the hood:** Zero external server. DuckDB runs **inside the JVM process** querying a `ZSTD`-compressed `.parquet` file directly. `SELECT ... FROM read_parquet(...)` spins up an 8-thread vectorized execution engine that decompresses only referenced columns on the fly and prunes row groups via min/max zone maps.
* **Pros:**
  * **Zero infrastructure:** no database containers, no network hops, no DB backups — all 5M rows fit in a single **225.7 MB** file.
  * **Fastest data readiness:** **6.85 s** from CSV to ZSTD Parquet, **0 s** index build.
  * Natural fit for **S3/R2 + Parquet per study** architectures where each client/analysis is an isolated file.
* **Cons:**
  * No inverted text indexes: every `ILIKE '%...%'` scans the column in parallel (~300–590 ms at 5M rows; multi-second at 50M rows).
  * Consumes RAM inside your own application process (**5.59 GB RSS** peak at 5M rows).
  * Designed for analytical reads and atomic file replacement, not concurrent multi-user row writes.
* **When to choose it:** When each marketing study is isolated (<3M rows per file) and you want **near-zero infrastructure cost** backed by Object Storage.

---

### 1.5. OpenSearch 2.18 (Inverted Index with `wildcard` Fields)
* **How it works under the hood:** Powered by Apache Lucene. All 8 text columns use the specialized `wildcard` field type, which builds an internal 3-gram inverted index designed for `*substring*` queries (`case_insensitive: true`), followed by finite-automaton verification on candidate documents. Also includes an aggressive Shard Request Cache for `size: 0` count/aggregation queries.
* **Pros:**
  * Strong on heavy multi-column intersections (`Q4` all 8 columns: **79.0 ms** at 5M rows) as Lucene quickly narrows posting lists.
  * Sub-10 ms warm repeated counts/aggregations (**4–6 ms** via shard request cache).
  * Mature horizontal sharding and full-text relevance features (synonyms, fuzziness, BM25 scoring).
* **Cons:**
  * **Slow bulk ingestion:** **238 seconds** (~4 min) to index 5M docs (`21k docs/s`).
  * **High RAM footprint:** **5.09 GB** (JVM heap + Lucene page cache).
  * **Severe latency on broad sorted wildcards & cold aggregations:** `Q1/Q2 > 2.2 s`, cold `Q8` **13.9 s** as automaton checks run across hundreds of thousands of candidates.
  * Heavy operational footprint + dual-write synchronization with your relational DB.
* **When to choose it:** When you already operate an OpenSearch/Elasticsearch cluster and need advanced full-text relevance or multi-node horizontal scaling (using tokenized/ngram analyzers instead of raw `wildcard` on hot fields).

---

### 1.6. Meilisearch 1.12 (LMDB + `containsFilter`)
* **How it works under the hood:** Written in Rust for sub-50 ms typo-tolerant *search-as-you-type*. Uses **LMDB** memory-mapped files precomputing rich prefix/filter structures. We enabled `containsFilter: true` so `CONTAINS` works across all 8 text columns simultaneously.
* **Pros:**
  * Blazing fast on focused single-column lookups (`Q1 = 11.3 ms`, `Q6 = 4.3 ms`, `Q9 = 49.2 ms`).
  * Clean, developer-friendly HTTP API.
* **Cons (empirically confirmed at 5M rows):**
  * **Extreme disk bloat:** **19.22 GB (19,678 MB)** for a 2.03 GB CSV (**87x larger than DuckDB**, **74x larger than ClickHouse**). Projected to ~**192 GB** at 50M rows.
  * **Slowest indexing in the arena:** **339 seconds** (5m 39s) and required raising `ulimit nofile` to `65536` to avoid `too_many_open_files`.
  * **No SQL-style aggregations (`AVG`/`SUM`):** Q8 is unsupported natively.
  * **Capped total hit counts:** truncates exact counts at `maxTotalHits` (`20,000+` vs `98,857`).
* **When to choose it:** Instant catalog/docs/SaaS search under **~1M documents** where typo tolerance matters — **not** multi-million-row analytical tables with 8 substring filters and `AVG`/`SUM` metrics.

---

## 2. Ingestion Pipeline & Caching Decisions (Pros & Cons)

### 2.1. End-to-End Ingestion Sequence

```mermaid
sequenceDiagram
    actor User as Analyst (Frontend)
    participant API as Java 21 Backend
    participant Cache as L1 Caffeine + L2 Valkey (30d TTL)
    participant RMQ as RabbitMQ 4 (Queue + DLQ)
    participant Worker as Workers (Virtual Threads)
    participant Ads as Mock Google Ads API
    participant DB as Target Engine (COPY / Bulk)

    User->>API: POST /api/ingestion/jobs (seeds + settings)
    User-->>API: GET /events (live SSE subscription)
    API->>API: Normalize & deduplicate input seeds
    API->>Cache: Check cached seed expansions (30-day TTL)
    Cache-->>API: Return cache hits (0 external API calls)
    API->>RMQ: Publish remaining seeds in ≤100-seed batches
    loop Per batch (N concurrent Virtual Threads)
        Worker->>RMQ: Consume message (manual ACK)
        Worker->>Worker: Acquire permit (TokenBucketRateLimiter)
        Worker->>Ads: POST /keywords:generate (≤100 seeds)
        alt HTTP 429 / 503
            Worker->>Worker: Exponential Backoff + Jitter (up to 5 tries)
            Note over Worker,RMQ: Exhausted retries -> NACK -> ingestion.dlq
        else HTTP 200
            Worker->>Cache: Store expansion per seed (30d TTL)
            Worker->>Worker: Append to Micro-Batch Buffer (15,000 rows)
            Worker->>RMQ: basicAck
        end
    end
    Worker->>DB: Native Bulk Flush (COPY / HTTP CSV / _bulk)
    API->>DB: Deferred index creation (optional)
    API-->>User: SSE status=COMPLETED + final telemetry
```

### 2.2. Why RabbitMQ? Queue & Orchestration Trade-Offs

| Technology | Pros | Cons | Best Fit for This Workload |
| :--- | :--- | :--- | :--- |
| **RabbitMQ 4 (used here)** | Lightweight (~150 MB RAM), ideal for work queues with per-batch ACK, `prefetch`, and native Dead Letter Queues. Direct modern evolution of the original architecture. | Does not natively manage multi-day pauses or durable workflow state (app tracks job state). | Jobs lasting minutes to a few hours needing clean ≤100-seed batch decoupling, retries, and DLQ with minimal ops overhead. |
| **Temporal** | Durable execution: if daily Google Ads quota runs out mid-job on 50M keywords, workflows sleep until quota resets and resume at exact batch #4,321. | Extra infrastructure (Temporal server + backing DB + steeper learning curve). | **Top enterprise production pick** for long-running (multi-hour/multi-day) workflows with strict daily quotas and multi-step orchestration. |
| **Kafka / Redpanda** | Extreme throughput, event replay, and independent multi-consumer fan-out at different paces. | Overkill for simple task queues with individual ACK/DLQ semantics. | Only if you need a persistent event log consumed independently by multiple downstream services (analytics, ML, billing). |
| **Valkey / Redis Streams** | Reuses the exact same Valkey instance already serving L2 cache (fewer containers). | Less ergonomic DLQ and durability guarantees than RabbitMQ or Temporal. | Tiny teams optimizing for the smallest possible infrastructure footprint. |

### 2.3. Two-Tier Caching Strategy (L1 Caffeine + L2 Valkey)

1. **Seed Deduplication Cache (30-Day TTL):**
   * *Why:* Google Ads Keyword Planner monthly search volume updates roughly once per month.
   * *How:* Checks **L1 (in-JVM Caffeine)** in nanoseconds; on miss checks **L2 (Valkey/Redis)** shared across worker replicas and surviving restarts. Automatically degrades to L1-only if Valkey is stopped.
   * *Measured impact:* Re-running an ingestion job with 251 identical seeds dropped external API calls from **7 calls (with 1 HTTP 429 retry)** down to **0 API calls** (100% cache hit).
2. **Explorer Query Result Cache (60-Second TTL, Opt-In):**
   * *Why:* Prevents repeated `COUNT(*)` and analytical scans when analysts tweak sorting/pagination or share dashboards.
   * *How:* Keys on SHA-256 of `(engineId + SearchFilter)` across L1 Caffeine + L2 Valkey. Toggleable live in the Explorer UI (**Query Cache 60s** — verified `190 ms → 0.37 ms`). **Always bypassed during benchmarks** so raw engine latencies are measured honestly.

---

## 3. How to Use the Application

1. **`Benchmark Colosseum` Tab:**
   * **Executive View:** built for non-technical stakeholders (0–100 Radar chart, traffic-light scorecard with UX perception zones `<100ms Instant`, plain-language recommendations, and an **Interactive Scale Projector** sliding from 2M to 100M rows).
   * **Technical View:** bulk load vs. index build stacked bars, disk vs. peak RAM, Q1–Q9 latency bars with **Warm p50 / Warm p95 / Cold** and **Linear / Log** toggles, plus the full match-verified heatmap.
   * Use the run selector dropdown to switch between `colosseum-5m` and `colosseum-2m`.
2. **`8-Col Explorer` Tab:**
   * Switch live between any online engine in the top bar.
   * Type into any of the **8 text column filters** (240 ms debounce + `AbortController`) or click a *Nightmare* preset.
   * Click **Race All Online Engines** to execute your exact filter in parallel across all running engines.
   * Toggle **View SQL** + **EXPLAIN plan** to inspect native queries and execution plans, or click **Stream CSV** to download up to 100,000 filtered rows in streaming mode.
3. **`Ingestion Studio` Tab:**
   * Configure seeds, variants per seed, batch size (≤100), Virtual Thread concurrency, simulated latency, and `429` error percentage.
   * Select one or more target engines (*fan-out*) and watch live SSE progress, throughput (`rows/s`), `429` backoff retries, DLQ, and 30-day cache savings.
