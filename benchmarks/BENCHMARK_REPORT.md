# Search Nightmare — Multi-Engine Benchmark Report

- **Run ID:** `colosseum-2m`
- **Timestamp:** `2026-12-28T21:44:57.644231215Z`
- **Dataset:** `2,000,000` rows (5 analyses, `813.2 MB` raw CSV)
- **Warm iterations per query:** `5`
- **Hardware:** `Linux 7.3.11-arch1-2`, 16 host CPUs, 31789 MB host RAM, Java `21.0.13.1`
- **Container Limits:** `6 GB RAM / 8 CPUs per engine container (isolated runs)`

## 1. Ingestion, Indexing & Storage Footprint

| Engine | Status | Bulk Load | Throughput | Index Build | Total Ready | Data (MB) | Indexes (MB) | Total Disk (MB) | Peak RAM (MB) |
| :--- | :---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| **PostgreSQL 17 (pg_trgm GIN)** | SUCCESS | 7.44s | 268,709 r/s | 70.75s | **78.19s** | 919.9 | 1359.6 | **2279.5** | 2044.9 |
| **PostgreSQL + ParadeDB (BM25)** | SUCCESS | 5.83s | 342,877 r/s | 10.57s | **16.41s** | 917.9 | 321.3 | **1239.2** | 964.0 |
| **ClickHouse (MergeTree + ngram)** | SUCCESS | 2.25s | 889,680 r/s | 9.17s | **11.42s** | 101.7 | 5.4 | **107.1** | 1710.1 |
| **OpenSearch 2.18 (Inverted Index)** | SUCCESS | 93.81s | 21,321 r/s | 1.59s | **95.40s** | 1500.8 | 0.0 | **1500.8** | 3917.8 |
| **Meilisearch 1.12 (LMDB)** | SUCCESS | 16.69s | 119,839 r/s | 90.85s | **107.54s** | 7607.7 | 0.0 | **7607.7** | 2119.7 |
| **DuckDB + Parquet (Embedded)** | SUCCESS | 2.08s | 959,693 r/s | 0.00s | **2.08s** | 90.4 | 0.0 | **90.4** | 3298.0 |

## 2. Query Latency Matrix — Warm p50 (ms)

| Query | Description | postgres | paradedb | clickhouse | opensearch | meilisearch | duckdb |
| :--- | :--- | ---: | ---: | ---: | ---: | ---: | ---: |
| **Q1** | Selective 1-Col Substring | 55.4 ms | 22.4 ms | 109.4 ms | 990.6 ms | 7.2 ms | 245.4 ms |
| **Q2** | Realistic 3-Col Filter | 113.6 ms | 22.6 ms | 101.2 ms | 907.6 ms | 64.0 ms | 258.2 ms |
| **Q3** | Heavy 5-Col Simultaneous | 164.7 ms | 37.6 ms | 121.1 ms | 404.1 ms | 76.6 ms | 316.3 ms |
| **Q4** | Nightmare ALL 8 Columns | 147.5 ms | 37.2 ms | 107.0 ms | 42.8 ms | 97.9 ms | 288.9 ms |
| **Q5** | Low-Selectivity + Sort Top 50 | 16.8 ms | 23.6 ms | 122.8 ms | 144.7 ms | 73.2 ms | 202.5 ms |
| **Q6** | Short 2-Char Substring | 16.9 ms | 18.4 ms | 119.8 ms | 122.2 ms | 3.4 ms | 179.9 ms |
| **Q7** | Broad Exact COUNT(*) | 215.8 ms | 25.7 ms | 65.6 ms | 4.3 ms | 70.0 ms | 179.3 ms |
| **Q8** | Analytical Aggregation | 146.8 ms | 39.6 ms | 51.0 ms | 6.5 ms | N/A | 153.7 ms |
| **Q9** | Deep Pagination (Offset 5,000) | 46.8 ms | 66.1 ms | 164.8 ms | 1122.9 ms | 24.8 ms | 203.7 ms |

## 3. Cold vs Warm p95 Latency & Match Count Verification

### Q1 — Selective 1-Col Substring
> landing_url contains 'pegasus' (selective ~1% match, top 50 by volume)

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 58.3 | 55.4 | 59.4 | 50 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 24.2 | 22.4 | 33.2 | 50 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 139.1 | 109.4 | 137.8 | 50 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 1128.7 | 990.6 | 1030.2 | 50 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | 77.6 | 7.2 | 10.9 | 20,000+ | Token / Prefix / Contains |
| DuckDB + Parquet (Embedded) | 271.7 | 245.4 | 308.7 | 50 | Exact Substring (ILIKE) |

### Q2 — Realistic 3-Col Filter
> keyword='running' + geo_target='madrid' + brand='nike' (top 50)

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 112.2 | 113.6 | 119.2 | 50 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 22.0 | 22.6 | 28.8 | 50 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 99.4 | 101.2 | 107.2 | 50 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 917.0 | 907.6 | 915.1 | 50 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | 104.4 | 64.0 | 64.6 | 5,327+ | Token / Prefix / Contains |
| DuckDB + Parquet (Embedded) | 280.4 | 258.2 | 263.1 | 50 | Exact Substring (ILIKE) |

### Q3 — Heavy 5-Col Simultaneous
> keyword='ofertas' + category='tecnología' + geo='españa' + campaign='mobile' + snippet='envío'

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 171.4 | 164.7 | 169.0 | 50 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 33.6 | 37.6 | 39.5 | 50 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 117.1 | 121.1 | 140.5 | 50 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 441.0 | 404.1 | 449.7 | 50 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | 121.0 | 76.6 | 77.1 | 1,251+ | Token / Prefix / Contains |
| DuckDB + Parquet (Embedded) | 307.7 | 316.3 | 373.5 | 50 | Exact Substring (ILIKE) |

### Q4 — Nightmare ALL 8 Columns
> All 8 text columns filtered simultaneously (keyword, seed, category, brand, geo, campaign, url, snippet)

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 146.8 | 147.5 | 161.7 | 41 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 62.2 | 37.2 | 41.6 | 41 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 118.4 | 107.0 | 114.5 | 41 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 48.4 | 42.8 | 76.8 | 41 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | 135.1 | 97.9 | 101.4 | 41+ | Token / Prefix / Contains |
| DuckDB + Parquet (Embedded) | 297.1 | 288.9 | 302.4 | 41 | Exact Substring (ILIKE) |

### Q5 — Low-Selectivity + Sort Top 50
> keyword='comprar' + geo='españa' ORDER BY search_volume DESC LIMIT 50 (classic GIN heap-sort stress)

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 15.4 | 16.8 | 16.9 | 50 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 25.1 | 23.6 | 30.8 | 50 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 119.3 | 122.8 | 128.2 | 50 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 1458.6 | 144.7 | 1284.8 | 50 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | 125.2 | 73.2 | 83.9 | 20,000+ | Token / Prefix / Contains |
| DuckDB + Parquet (Embedded) | 204.1 | 202.5 | 205.7 | 50 | Exact Substring (ILIKE) |

### Q6 — Short 2-Char Substring
> geo_target contains 'ma' (exposes 3-gram index blind spot on <3 chars)

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 11.1 | 16.9 | 20.9 | 50 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 26.1 | 18.4 | 25.1 | 50 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 124.0 | 119.8 | 125.6 | 50 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 82.4 | 122.2 | 1696.2 | 50 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | 32.7 | 3.4 | 4.1 | 20,000+ | Token / Prefix / Contains |
| DuckDB + Parquet (Embedded) | 181.8 | 179.9 | 201.5 | 50 | Exact Substring (ILIKE) |

### Q7 — Broad Exact COUNT(*)
> Exact match count for keyword='ofertas' + campaign_tag='mobile'

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 225.8 | 215.8 | 222.2 | 39,797 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 31.6 | 25.7 | 29.7 | 39,797 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 63.5 | 65.6 | 65.9 | 39,797 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 1970.0 | 4.3 | 5.5 | 39,797 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | 70.6 | 70.0 | 72.0 | 20,000+ | Token / Prefix / Contains |
| DuckDB + Parquet (Embedded) | 182.4 | 179.3 | 215.9 | 39,797 | Exact Substring (ILIKE) |

### Q8 — Analytical Aggregation
> COUNT(*), AVG(cpc_cents), SUM(search_volume) for category='deportes' + geo='españa' + campaign='performance'

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 148.3 | 146.8 | 151.5 | 76,522 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 61.0 | 39.6 | 44.0 | 76,522 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 46.1 | 51.0 | 74.2 | 76,522 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 5381.4 | 6.5 | 8.5 | 76,522 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | - | - | - | - | Engine does not natively support SQL-style AVG/SUM aggregations |
| DuckDB + Parquet (Embedded) | 158.1 | 153.7 | 156.4 | 76,522 | Exact Substring (ILIKE) |

### Q9 — Deep Pagination (Offset 5,000)
> geo='españa' + campaign='2026' ORDER BY search_volume DESC LIMIT 50 OFFSET 5000

| Engine | Cold (ms) | Warm p50 (ms) | Warm p95 (ms) | Matches | Semantics / Notes |
| :--- | ---: | ---: | ---: | ---: | :--- |
| PostgreSQL 17 (pg_trgm GIN) | 64.0 | 46.8 | 48.1 | 50 | Exact Substring (ILIKE) |
| PostgreSQL + ParadeDB (BM25) | 71.0 | 66.1 | 69.4 | 50 | Token / Substring Hybrid |
| ClickHouse (MergeTree + ngram) | 176.3 | 164.8 | 170.8 | 50 | Exact Substring (ILIKE) |
| OpenSearch 2.18 (Inverted Index) | 1118.6 | 1122.9 | 2153.0 | 50 | Exact Substring (Wildcard/Ngram) |
| Meilisearch 1.12 (LMDB) | 59.3 | 24.8 | 26.9 | 20,000+ | Token / Prefix / Contains |
| DuckDB + Parquet (Embedded) | 201.6 | 203.7 | 206.3 | 50 | Exact Substring (ILIKE) |

