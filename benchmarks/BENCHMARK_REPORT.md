# Search Nightmare — Multi-Engine Benchmark Report

- **Run ID:** `colosseum-5m`
- **Timestamp:** `2026-12-28T22:18:26.154656954Z`
- **Dataset:** `5,000,000` rows (5 analyses, `2034.6 MB` raw CSV)
- **Warm iterations per query:** `5`
- **Hardware:** `Linux 7.3.11-arch1-2`, 16 host CPUs, 31789 MB host RAM, Java `21.0.13.1`
- **Container Limits:** `6 GB RAM / 8 CPUs per engine container (isolated runs)`

## 1. Ingestion, Indexing & Storage Footprint

| Engine | Status | Bulk Load | Throughput | Index Build | Total Ready | Data (MB) | Indexes (MB) | Total Disk (MB) | Peak RAM (MB) |
| :--- | :---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| **PostgreSQL 17 (pg_trgm GIN)** | SUCCESS | 16.76s | 298,294 r/s | 174.01s | **190.77s** | 2295.7 | 3074.9 | **5370.6** | 2454.5 |
| **PostgreSQL + ParadeDB (BM25)** | SUCCESS | 15.55s | 321,564 r/s | 35.71s | **51.26s** | 2294.8 | 789.5 | **3084.3** | 3108.9 |
| **ClickHouse (MergeTree + ngram)** | SUCCESS | 5.42s | 921,999 r/s | 7.29s | **12.71s** | 253.3 | 12.3 | **265.7** | 2604.0 |
| **OpenSearch 2.18 (Inverted Index)** | SUCCESS | 236.81s | 21,114 r/s | 1.22s | **238.03s** | 3619.1 | 0.0 | **3619.1** | 5092.4 |
| **Meilisearch 1.12 (LMDB)** | SUCCESS | 37.03s | 135,029 r/s | 301.93s | **338.96s** | 19677.9 | 0.0 | **19677.9** | 3545.1 |
| **DuckDB + Parquet (Embedded)** | SUCCESS | 6.85s | 729,501 r/s | 0.00s | **6.85s** | 225.7 | 0.0 | **225.7** | 5593.1 |

## 2. Query Latency Matrix — Warm p50 (ms)

| Query | Description | postgres | paradedb | clickhouse | opensearch | meilisearch | duckdb |
| :--- | :--- | ---: | ---: | ---: | ---: | ---: | ---: |
| **Q1** | Selective 1-Col Substring | 70.7 ms | 19.6 ms | 257.7 ms | 2416.2 ms | 11.3 ms | 318.3 ms |
| **Q2** | Realistic 3-Col Filter | 271.0 ms | 27.5 ms | 242.0 ms | 2223.9 ms | 135.6 ms | 471.5 ms |
| **Q3** | Heavy 5-Col Simultaneous | 168.5 ms | 45.4 ms | 290.2 ms | 938.5 ms | 159.1 ms | 594.2 ms |
| **Q4** | Nightmare ALL 8 Columns | 233.1 ms | 47.0 ms | 248.2 ms | 79.0 ms | 208.6 ms | 555.5 ms |
| **Q5** | Low-Selectivity + Sort Top 50 | 14.3 ms | 33.5 ms | 298.5 ms | 133.0 ms | 150.4 ms | 212.1 ms |
| **Q6** | Short 2-Char Substring | 27.9 ms | 25.1 ms | 267.8 ms | 112.3 ms | 4.3 ms | 192.9 ms |
| **Q7** | Broad Exact COUNT(*) | 520.0 ms | 25.2 ms | 145.1 ms | 4.6 ms | 149.7 ms | 355.6 ms |
| **Q8** | Analytical Aggregation | 323.3 ms | 69.2 ms | 110.0 ms | 6.1 ms | N/A | 312.1 ms |
| **Q9** | Deep Pagination (Offset 5,000) | 41.2 ms | 106.5 ms | 369.9 ms | 1665.5 ms | 49.2 ms | 210.9 ms |

## 3. Cold vs Warm p95 Latency & Match Count Verification

### Q1 — Selective 1-Col Substring
> landing_url contains 'pegasus' (selective ~1% match, top 50 by volume)

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 152.5 | 70.7 | 75.3 | 50 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 39.2 | 19.6 | 21.5 | 50 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 253.4 | 257.7 | 277.4 | 50 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 2871.0 | 2416.2 | 2444.5 | 50 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | 172.5 | 11.3 | 12.1 | 20,000+ | Token / Prefix / Contains |
| DuckDB + Parquet (Embedded) | 328.1 | 318.3 | 354.4 | 50 | Exact Substring (ILIKE) |

### Q2 — Realistic 3-Col Filter
> keyword='running' + geo_target='madrid' + brand='nike' (top 50)

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 610.3 | 271.0 | 284.7 | 50 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 34.1 | 27.5 | 47.6 | 50 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 222.5 | 242.0 | 249.9 | 50 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 2514.8 | 2223.9 | 2254.8 | 50 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | 194.0 | 135.6 | 137.3 | 13,427+ | Token / Prefix / Contains |
| DuckDB + Parquet (Embedded) | 483.5 | 471.5 | 493.8 | 50 | Exact Substring (ILIKE) |

### Q3 — Heavy 5-Col Simultaneous
> keyword='ofertas' + category='tecnología' + geo='españa' + campaign='mobile' + snippet='envío'

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 432.3 | 168.5 | 204.8 | 50 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 77.4 | 45.4 | 61.5 | 50 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 306.7 | 290.2 | 303.9 | 50 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 1494.1 | 938.5 | 1090.9 | 50 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | 260.7 | 159.1 | 163.8 | 2,991+ | Token / Prefix / Contains |
| DuckDB + Parquet (Embedded) | 623.6 | 594.2 | 611.6 | 50 | Exact Substring (ILIKE) |

### Q4 — Nightmare ALL 8 Columns
> All 8 text columns filtered simultaneously (keyword, seed, category, brand, geo, campaign, url, snippet)

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 287.7 | 233.1 | 236.5 | 50 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 52.9 | 47.0 | 48.2 | 50 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 267.2 | 248.2 | 262.6 | 50 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 393.7 | 79.0 | 143.6 | 50 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | 301.4 | 208.6 | 218.0 | 98+ | Token / Prefix / Contains |
| DuckDB + Parquet (Embedded) | 534.3 | 555.5 | 588.4 | 50 | Exact Substring (ILIKE) |

### Q5 — Low-Selectivity + Sort Top 50
> keyword='comprar' + geo='españa' ORDER BY search_volume DESC LIMIT 50 (classic GIN heap-sort stress)

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 13.2 | 14.3 | 20.9 | 50 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 36.7 | 33.5 | 41.4 | 50 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 279.6 | 298.5 | 309.6 | 50 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 3616.2 | 133.0 | 3179.0 | 50 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | 292.2 | 150.4 | 154.3 | 20,000+ | Token / Prefix / Contains |
| DuckDB + Parquet (Embedded) | 209.1 | 212.1 | 213.4 | 50 | Exact Substring (ILIKE) |

### Q6 — Short 2-Char Substring
> geo_target contains 'ma' (exposes 3-gram index blind spot on <3 chars)

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 14.9 | 27.9 | 36.6 | 50 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 41.2 | 25.1 | 29.9 | 50 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 278.1 | 267.8 | 271.7 | 50 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 139.4 | 112.3 | 4301.2 | 50 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | 109.5 | 4.3 | 5.5 | 20,000+ | Token / Prefix / Contains |
| DuckDB + Parquet (Embedded) | 189.1 | 192.9 | 203.9 | 50 | Exact Substring (ILIKE) |

### Q7 — Broad Exact COUNT(*)
> Exact match count for keyword='ofertas' + campaign_tag='mobile'

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 873.7 | 520.0 | 535.1 | 98,857 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 27.1 | 25.2 | 28.8 | 98,857 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 126.9 | 145.1 | 181.1 | 98,857 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 4916.8 | 4.6 | 7.2 | 98,857 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | 141.0 | 149.7 | 156.8 | 20,000+ | Token / Prefix / Contains |
| DuckDB + Parquet (Embedded) | 354.7 | 355.6 | 368.4 | 98,857 | Exact Substring (ILIKE) |

### Q8 — Analytical Aggregation
> COUNT(*), AVG(cpc_cents), SUM(search_volume) for category='deportes' + geo='españa' + campaign='performance'

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 526.9 | 323.3 | 354.6 | 191,281 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 84.6 | 69.2 | 77.2 | 191,281 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 114.5 | 110.0 | 120.7 | 191,281 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 13924.5 | 6.1 | 8.4 | 191,281 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | - | - | - | - | Engine does not natively support SQL-style AVG/SUM aggregations |
| DuckDB + Parquet (Embedded) | 319.9 | 312.1 | 507.5 | 191,281 | Exact Substring (ILIKE) |

### Q9 — Deep Pagination (Offset 5,000)
> geo='españa' + campaign='2026' ORDER BY search_volume DESC LIMIT 50 OFFSET 5000

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 70.0 | 41.2 | 45.8 | 50 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 340.3 | 106.5 | 138.4 | 50 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 399.3 | 369.9 | 394.4 | 50 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 1667.2 | 1665.5 | 5396.1 | 50 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | 253.9 | 49.2 | 76.3 | 20,000+ | Token / Prefix / Contains |
| DuckDB + Parquet (Embedded) | 224.4 | 210.9 | 214.8 | 50 | Exact Substring (ILIKE) |

