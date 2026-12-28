# Search Nightmare

> **8 years later. 8 filterable text columns. 6 database engines. 1 arena.**

`search-nightmare` is born from a real engineering war story: a marketing analytics app built 8 years ago that took massive keyword lists, dispatched batches to the Google Ads API via RabbitMQ, and stored millions of combinatorial results in a SQL table with **8 simultaneously filterable text columns** (`LIKE '%...%'`), turning indexes into an unmanageable nightmare.

This repository is the **2026 rematch**: a complete full-stack application split into **independent modules** (`backend/` in Java 21 + Spring Boot 3.4 and `frontend/` in React 18 + TypeScript + Vite), a **production-grade asynchronous ingestion pipeline**, and an **isolated multi-engine benchmark arena** pitting **6 distinct storage architectures** head-to-head on millions of realistic rows.

---

## System Architecture

```mermaid
flowchart LR
    UI["Frontend SPA\n(React + TS + Vite + Recharts)"] -->|REST / SSE| API["Java 21 Backend\n(Spring Boot 3.4 · Virtual Threads)"]

    subgraph Ingestion["Asynchronous Ingestion Pipeline"]
        API --> SPL["Seed Splitter\n& Deduplication"]
        SPL --> CACHE["Two-Tier Cache (30d TTL)\nL1 Caffeine + L2 Valkey"]
        SPL -->|Batches ≤100 seeds| RMQ["RabbitMQ 4\nQueue + DLQ"]
        RMQ --> WRK["Virtual Thread Workers\nToken Bucket + 429 Backoff"]
        WRK -->|HTTP POST| MOCK["Mock Google Ads API\nLatency + Simulated 429s"]
        WRK --> BUF["Micro-Batch Flusher\n(15k-row chunks)"]
    end

    subgraph Colosseum["6 Engines via SearchEngineAdapter SPI"]
        BUF --> PG["PostgreSQL 17\npg_trgm GIN + Partitioning"]
        BUF --> PDB["PostgreSQL + ParadeDB\nBM25 (Rust Tantivy)"]
        BUF --> CH["ClickHouse\nMergeTree + ngrambf_v1"]
        BUF --> OS["OpenSearch 2.18\nWildcard Trigram Index"]
        BUF --> MEILI["Meilisearch 1.12\nLMDB + CONTAINS"]
        BUF --> DUCK["DuckDB + Parquet\nEmbedded in JVM (ZSTD)"]
    end
```

---

## Real Colosseum Benchmark Results (5,000,000 Rows · 2.03 GB Raw CSV)

Executed in **strictly isolated Docker containers** (one engine running at a time) under identical hardware caps (**6 GB RAM / 8 CPUs**) on Linux (16 host CPUs, 32 GB RAM, Java 21). Deterministic dataset with realistic Zipfian marketing distributions.

> Both the **2-million-row run** (`colosseum-2m.json`) and the definitive **5-million-row run** (`colosseum-5m.json`) are committed under `benchmarks/results/` and can be compared side-by-side in the web UI run selector.

See full cold/warm p95 latency breakdowns and exact match count verification in [`benchmarks/BENCHMARK_REPORT.md`](./benchmarks/BENCHMARK_REPORT.md).

### Executive Visual Summary (Stakeholder-Ready)

![Executive Scorecard](./benchmarks/charts/04-executive-scorecard.svg?v=2)

![Analyst Wait Time](./benchmarks/charts/01-analyst-wait-time.svg?v=2)

![Storage Cost and 50M Scale Projection](./benchmarks/charts/02-storage-cost-scale.svg?v=2)

![Time to Data Ready](./benchmarks/charts/03-time-to-ready.svg?v=2)

### 1. Bulk Ingestion, Indexing, Disk Footprint & Peak RAM (5M Rows)

| Engine | Architecture | Bulk Load | Throughput | Index Build | Total Ready | Total Disk | Peak RAM |
| :--- | :--- | ---: | ---: | ---: | ---: | ---: | ---: |
| **DuckDB + Parquet** | Embedded OLAP (ZSTD) | 6.85 s | 729,501 r/s | 0.00 s | **6.85 s** | **225.7 MB** | 5,593 MB |
| **ClickHouse 24.12** | Columnar (`MergeTree`) | **5.42 s** | **921,999 r/s** | 7.29 s | **12.71 s** | **265.7 MB** | 2,604 MB |
| **PostgreSQL + ParadeDB** | Relational + BM25 (Rust) | 15.55 s | 321,564 r/s | 35.71 s | **51.26 s** | 3,084.3 MB | 3,109 MB |
| **PostgreSQL 17 (`pg_trgm`)** | Relational + 8× GIN | 16.76 s | 298,294 r/s | 174.01 s | 190.77 s | 5,370.6 MB | **2,455 MB** |
| **OpenSearch 2.18** | Inverted Index (`wildcard`) | 236.81 s | 21,114 r/s | 1.22 s | 238.03 s | 3,619.1 MB | 5,092 MB |
| **Meilisearch 1.12** | LMDB Instant Search (`CONTAINS`) | 37.03 s | 135,029 r/s | 301.93 s | 338.96 s | **19,677.9 MB** | 3,545 MB |

### 2. Query Latency Matrix — Warm p50 (ms) on 5,000,000 Rows

| Query | Scenario | Postgres `pg_trgm` | ParadeDB BM25 | ClickHouse | OpenSearch | Meilisearch | DuckDB Parquet |
| :--- | :--- | ---: | ---: | ---: | ---: | ---: | ---: |
| **Q1** | Selective 1-col substring (`landing_url` ~1%) | 70.7 ms | 19.6 ms | 257.7 ms | 2,416.2 ms | **11.3 ms** | 318.3 ms |
| **Q2** | Realistic 3-col filter (`running`+`madrid`+`nike`) | 271.0 ms | **27.5 ms** | 242.0 ms | 2,223.9 ms | 135.6 ms | 471.5 ms |
| **Q3** | Heavy 5-col simultaneous filter (accents + `_`) | 168.5 ms | **45.4 ms** | 290.2 ms | 938.5 ms | 159.1 ms | 594.2 ms |
| **Q4** | **ALL 8 text columns filtered at once** | 233.1 ms | **47.0 ms** | 248.2 ms | 79.0 ms | 208.6 ms | 555.5 ms |
| **Q5** | Low selectivity + `ORDER BY vol DESC LIMIT 50` | **14.3 ms** | 33.5 ms | 298.5 ms | 133.0 ms | 150.4 ms | 212.1 ms |
| **Q6** | Short 2-char substring (`%ma%`) | 27.9 ms | 25.1 ms | 267.8 ms | 112.3 ms | **4.3 ms** | 192.9 ms |
| **Q7** | Broad exact `COUNT(*)` (98,857 hits) | 520.0 ms | 25.2 ms | 145.1 ms | **4.6 ms*** | 149.7 ms† | 355.6 ms |
| **Q8** | Analytics `AVG(cpc)` + `SUM(vol)` (191,281 hits) | 323.3 ms | 69.2 ms | 110.0 ms | **6.1 ms*** | N/A | 312.1 ms |
| **Q9** | Deep pagination (`OFFSET 5000`, sorted) | **41.2 ms** | 106.5 ms | 369.9 ms | 1,665.5 ms | 49.2 ms | 210.9 ms |

> \* OpenSearch aggressively caches repeated `size: 0` queries (cold runs: Q7 = **4,917 ms**, Q8 = **13,925 ms**).
> † Meilisearch caps exact hit counts at `maxTotalHits` (`20,000+` instead of `98,857`) and does not natively support SQL `AVG`/`SUM` aggregations.

---

## Engineering Takeaways (Scaling from 2M → 5M Rows)

1. **ClickHouse (#1 overall at 5M rows — 81/100):**
   * Moving from 2M to 5M rows pushes ClickHouse into the #1 overall spot thanks to unmatched scaling efficiency: **5 million rows compress down to just 265.7 MB on disk** (**20x smaller than Postgres `pg_trgm` and 74x smaller than Meilisearch**), load + 8 skipping indexes finish in **12.7 s** (922k rows/s), and cold analytics run in **114.5 ms** (**110.0 ms** warm). The clear choice when datasets grow toward 20M–500M+ rows.
2. **PostgreSQL + ParadeDB (#2 overall — 78/100, undisputed king of interactive query speed):**
   * If you want to stay on a **single PostgreSQL database over standard JDBC**, ParadeDB delivers jaw-dropping numbers at 5M rows: **27.5 ms** on Q2 (10x faster than `pg_trgm`), **47.0 ms** filtering **all 8 columns simultaneously**, **25.2 ms** exact `COUNT(*)` (21x faster than `pg_trgm`), with **4.9x faster indexing** (35.7 s vs 174 s) and a **3.9x smaller index** (790 MB vs 3.07 GB).
3. **Vanilla PostgreSQL 17 (`pg_trgm` GIN):**
   * At 5M rows, maintaining 8 GIN indexes starts to hurt: **190.8 s** ready time, **5.37 GB** disk footprint, and **520 ms** exact `COUNT(*)` (874 ms cold). Still excels at Top-N sorting (`Q5 = 14.3 ms`, `Q9 = 41.2 ms`) thanks to the composite B-Tree index.
4. **DuckDB + Parquet (embedded in JVM):**
   * **225.7 MB** on disk and **6.85 s** load time with zero external server, though at 5M rows full scans approach the 6 GB RAM ceiling (5.59 GB RSS) and take ~300–590 ms. Unbeatable for isolated per-project Parquet datasets (<3M rows per file on S3/R2).
5. **Why to avoid Meilisearch (and tread carefully with OpenSearch) for multi-million-row analytics tables:**
   * **Meilisearch** ballooned to **19.22 GB (19,678 MB)** on disk for just 5M rows (~192 GB projected at 50M), took **5m 39s** to index, caps exact counts, and lacks `AVG`/`SUM` aggregations.
   * **OpenSearch** nails 8-column intersections (**79 ms**), but requires **4 minutes** to bulk load 5M docs, uses **5.09 GB RAM**, and stalls at **2.2–13.9 s** on sorted wildcards and cold aggregations.

---

## Quick Decision Matrix: Pros, Cons & When to Choose Each Engine

| Engine | Key Pros | Key Cons | Best Fit |
| :--- | :--- | :--- | :--- |
| **ClickHouse 24.12** | Extreme compression (266 MB at 5M), load + 8 indexes in 12.7 s, linear scaling to 100M+ rows | Second DB alongside OLTP; not meant for row-by-row `UPDATE`/`DELETE` | Massive historical datasets (**20M–500M+ rows**), heavy analytics & cloud cost control |
| **PostgreSQL + ParadeDB** | Single Postgres DB + JDBC, fastest interactive latency (27–47 ms on 3–8 cols), `COUNT(*)` 21x faster than `pg_trgm` | Row-oriented table storage (3 GB at 5M); requires `pg_search` extension | **Best "all-in-one" choice** for Java/Spring apps up to ~30–50M rows |
| **PostgreSQL 17 (`pg_trgm`)** | Built-in on every managed Postgres (RDS/Cloud SQL/Supabase), fast Top-N with B-Tree | Slow index build (174 s at 5M), large indexes (3 GB), slow broad `COUNT(*)` (520 ms) | Managed Postgres where third-party extensions or extra engines aren't allowed (<2–5M active rows) |
| **DuckDB + Parquet** | Zero servers, 226 MB on disk, 6.9 s load, pairs naturally with S3/R2 per-study files | No inverted text indexes (~300–590 ms at 5M); uses host process RAM | Independent per-client/per-campaign datasets (<3M rows/file) with near-zero infra cost |
| **OpenSearch 2.18** | Fast 8-col intersection (79 ms), mature multi-node horizontal scaling, warm agg cache | Slow ingestion (238 s), high RAM (5.1 GB), slow sorted wildcards (>2 s on Q1/Q2) | Organizations already operating an OpenSearch cluster needing advanced full-text relevance |
| **Meilisearch 1.12** | Blazing fast single-field search (4–11 ms) and super simple HTTP API | Massive disk bloat (**19.2 GB** at 5M), 5m 39s indexing, no `AVG`/`SUM`, capped counts | Search-as-you-type catalogs (<1M docs) with typo tolerance — **not** analytical tables |

> For the deep technical breakdown (**how each engine works internally**, **ingestion sequence diagram**, **RabbitMQ vs Temporal vs Kafka vs Valkey Streams**, and **two-tier L1/L2 caching strategy**), read [**`docs/ARCHITECTURE_AND_TRADEOFFS.md`**](./docs/ARCHITECTURE_AND_TRADEOFFS.md).

---

## Repository Layout

```text
search-nightmare/
├── backend/              # Independent Java 21 + Spring Boot 3.4 module (see backend/README.md)
├── frontend/             # Independent React 18 + TS + Vite module (see frontend/README.md)
├── benchmarks/           # Methodology, JSON results, SVG charts & BENCHMARK_REPORT.md (see benchmarks/README.md)
├── docs/                 # Engine internals & full architecture trade-offs (see docs/ARCHITECTURE_AND_TRADEOFFS.md)
├── docker/               # Tuned PostgreSQL configuration
├── scripts/              # Isolated multi-engine runner (run-benchmarks.sh) + SVG generator (generate_charts.py)
├── data/                 # Locally generated CSV / Parquet datasets (gitignored)
└── docker-compose.yml    # Isolated profiles: rabbitmq, valkey, postgres, paradedb, clickhouse, opensearch, meilisearch, ui
```

Detailed module documentation:
* [Architecture & Trade-Offs (`docs/ARCHITECTURE_AND_TRADEOFFS.md`)](./docs/ARCHITECTURE_AND_TRADEOFFS.md) — Engine internals, pros/cons, queue alternatives (RabbitMQ vs Temporal vs Kafka), L1/L2 cache & user guide.
* [Backend (`backend/README.md`)](./backend/README.md) — Java 21 package layout, RabbitMQ + DLQ, L1/L2 Valkey cache, 6-engine SPI & REST/SSE API reference.
* [Frontend (`frontend/README.md`)](./frontend/README.md) — 8-Col Explorer, Side-by-Side Race, Ingestion Studio (SSE) & Benchmark Colosseum (Executive + Technical views).
* [Benchmarks (`benchmarks/README.md`)](./benchmarks/README.md) — Scientific methodology, Q1–Q9 catalog, 0–100 scorecard formula & how to reproduce at 2M / 5M / 10M rows.

---

## Quickstart

### 1. Start Core Infrastructure (PostgreSQL + RabbitMQ + Valkey)
```bash
docker compose --profile app up -d
# Optional: start all 6 database engines simultaneously for live multi-engine races in the Explorer
docker compose --profile all up -d
```

### 2. Start Backend (Java 21)
```bash
cd backend
./mvnw spring-boot:run
# API available at http://localhost:8080
# (If port 8080 is in use: SERVER_PORT=8081 MOCK_API_BASE_URL=http://localhost:8081 ./mvnw spring-boot:run)
```

### 3. Start Frontend (Independent Module)
```bash
# Option A: local Vite dev server (http://localhost:5173)
cd frontend && npm install && npm run dev

# Option B: production Nginx container (http://localhost:3000)
docker compose --profile ui up -d --build
# (If backend runs on an alternate port, e.g. 8081: BACKEND_PORT=8081 docker compose --profile ui up -d --build)
```

### 4. Reproduce the Full 6-Engine Benchmark Suite
```bash
# Run isolated 5-million-row benchmark (or pass 2000000 / 10000000)
./scripts/run-benchmarks.sh 5000000 colosseum-5m
```
