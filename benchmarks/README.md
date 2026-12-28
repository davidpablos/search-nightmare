# Search Nightmare — Benchmark Suite (`benchmarks/`)

This directory holds the scientific methodology, structured JSON runs (`benchmarks/results/`), auto-generated executive SVG charts (`benchmarks/charts/`), and the Markdown comparison report ([BENCHMARK_REPORT.md](./BENCHMARK_REPORT.md)) pitting **6 distinct storage & search architectures** against the exact same dataset, hardware ceiling, and 9 multi-column text queries.

---

## Methodology & Fairness Rules

To guarantee an apples-to-apples, reproducible benchmark with zero noisy-neighbor interference:

1. **Single Deterministic Dataset:** generated once in Java 21 (`SplittableRandom(20260808L)`) using realistic **Zipfian** marketing distributions (brands, geo hierarchies, URLs, underscored campaign codes, ad copy, and log-normal search volume/CPC). Random UUIDs are never used because they artificially inflate index selectivity.
2. **Strict Container Isolation:** `scripts/run-benchmarks.sh` starts **only one engine container at a time** under identical resource limits (**6 GB RAM / 8 CPUs**), runs bulk load + index build + Q1–Q9, samples disk usage & peak RAM (`docker stats`), saves results, and stops the container before starting the next contender.
3. **Phase Separation:** bulk ingestion and secondary index construction are timed separately:
   * **Bulk Load:** each engine's fastest native bulk path (`COPY`, HTTP CSV streaming, `_bulk`, Parquet ZSTD).
   * **Index Build:** 8 parallel `pg_trgm` GIN indexes in PostgreSQL, unified BM25 index in ParadeDB, 8 `ngrambf_v1` skipping indexes in ClickHouse, `_refresh` in OpenSearch, and async LMDB indexing queue in Meilisearch.
4. **Cold vs. Warm Measurements:** every query runs **1 cold iteration** + **5 warm iterations** to capture `cold`, `min`, `p50`, `p95`, `avg`, and `max`.
5. **Semantic Match Count Verification:** every query records how many rows matched so differences between exact substring engines (`ILIKE '%...%'` / `wildcard` / `CONTAINS`) and capped/token engines are completely transparent.
6. **Zero Application Caching:** the benchmark runner invokes `SearchEngineAdapter` directly, bypassing the web layer's L1/L2 query cache.

---

## Query Catalog (Q1–Q9)

| ID | Name | Applied Filter | What It Stress-Tests |
| :--- | :--- | :--- | :--- |
| **Q1** | Selective 1-Col Substring | `landing_url` contains `pegasus` (Top 50) | Selective (~1%) substring lookup inside URL paths |
| **Q2** | Realistic 3-Col Filter | `keyword='running'` + `geo='madrid'` + `brand='nike'` | Everyday marketing analyst filter |
| **Q3** | Heavy 5-Col Simultaneous | 5 text columns at once (incl. accents & underscores) | Multi-index bitmap / posting-list intersection |
| **Q4** | Nightmare ALL 8 Columns | **All 8 text columns filtered simultaneously** | The exact worst-case scenario behind this repository |
| **Q5** | Low-Selectivity + Sort Top 50 | `keyword='comprar'` + `geo='españa'` `ORDER BY search_volume DESC LIMIT 50` | Classic GIN/heap-sort stress test |
| **Q6** | Short 2-Char Substring | `geo_target` contains `ma` (2 characters) | 3-gram index blind spot (<3 chars) |
| **Q7** | Broad Exact `COUNT(*)` | `keyword='ofertas'` + `campaign_tag='mobile'` | Exact count over ~100k matching rows |
| **Q8** | Analytical Aggregation | `COUNT(*)`, `AVG(cpc_cents)`, `SUM(search_volume)` over 3 filters | True OLAP capability vs. pure search engines |
| **Q9** | Deep Pagination (`OFFSET 5000`) | `geo='españa'` + `campaign='2026'` `LIMIT 50 OFFSET 5000` | Sorted deep pagination cost |

---

## Executive Scorecard Formula (0–100)

Both [04-executive-scorecard.svg](./charts/04-executive-scorecard.svg) and the frontend **Executive View** Radar score each dimension via inverse log-normalization against the best and worst engine in the run (scale `15–100`, or `0` if unsupported):

| Dimension | Underlying Metric | Weight |
| :--- | :--- | :---: |
| **8-Col Filter Speed** | Warm p50 latency of **Q4** (all 8 text columns simultaneously) | **25%** |
| **Disk Efficiency** | Total disk footprint (`data + indexes` in MB) | **22%** |
| **Analytics (CPC/Vol)** | **Cold** latency of **Q8** (`COUNT`, `AVG`, `SUM` — measured cold to avoid rewarding repeated-query caches) | **20%** |
| **Time to Ready** | Total ready time (`loadTimeMs + indexBuildTimeMs`) | **20%** |
| **RAM Efficiency** | Peak container RAM (`docker stats` / `VmRSS`) | **13%** |

## Observed Scaling Shift (2M → 5M Rows)

Both runs are stored in `benchmarks/results/` (`colosseum-2m.json` and `colosseum-5m.json`):
* **At 2M rows:** **PostgreSQL + ParadeDB (80/100)** edged out **ClickHouse (78/100)**.
* **At 5M rows:** **ClickHouse (81/100)** overtakes #1 overall thanks to **265.7 MB** disk usage and **12.7 s** ready time, while **ParadeDB (78/100)** remains the fastest interactive query engine (27–47 ms on Q2/Q4, 25 ms exact `COUNT(*)`), and **Meilisearch** expands to **19.22 GB** on disk and **339 s** indexing.

---

## How to Reproduce or Scale to 5M / 10M Rows

From the repository root:

```bash
# Reproduce the definitive 5-million-row 6-engine suite
./scripts/run-benchmarks.sh 5000000 colosseum-5m

# Scale further to 10 million rows
./scripts/run-benchmarks.sh 10000000 colosseum-10m

# Run a subset of engines (e.g. Postgres vs ParadeDB vs ClickHouse)
ENGINES="postgres paradedb clickhouse" ./scripts/run-benchmarks.sh 5000000 pg-vs-ch-5m
```

Outputs are automatically generated at:
* `benchmarks/results/<runId>.json` & `benchmarks/results/latest.json` (served live by the **Benchmark Colosseum** tab).
* [benchmarks/BENCHMARK_REPORT.md](./BENCHMARK_REPORT.md) (full Markdown tables).
* `benchmarks/charts/*.svg` — 4 executive vector SVG charts regenerated automatically by `python3 scripts/generate_charts.py`:
  * [04-executive-scorecard.svg](./charts/04-executive-scorecard.svg) — Weighted 0–100 traffic-light scorecard.
  * [01-analyst-wait-time.svg](./charts/01-analyst-wait-time.svg) — Perceived analyst wait time with UX zones (`<100 ms` instant).
  * [02-storage-cost-scale.svg](./charts/02-storage-cost-scale.svg) — Real disk footprint + 10x scale projection.
  * [03-time-to-ready.svg](./charts/03-time-to-ready.svg) — Bulk load + index build readiness time.
