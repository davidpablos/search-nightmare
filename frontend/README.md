# Search Nightmare — Frontend (`frontend/`)

Independent Single Page Application built with **React 18 + TypeScript + Vite 6 + Tailwind CSS + Recharts + Lucide Icons**.

Communicates exclusively over HTTP/JSON and Server-Sent Events (SSE) with the `backend/` module (via Vite dev proxy locally or Nginx reverse proxy in Docker).

---

## Application Views

### 1. `8-Col Explorer` (`ExplorerTab.tsx`)
* **Live Engine Switcher:** seamlessly switch between PostgreSQL (`pg_trgm`), ParadeDB, ClickHouse, OpenSearch, Meilisearch, and DuckDB Parquet based on which engines are online.
* **8 Independent Text Filters:** 240 ms debounced inputs with `AbortController` in-flight cancellation so rapid typing never piles up stale queries.
* **Nightmare Presets:** one-click shortcuts for representative workloads (Q1 selective URL, Q2 3-col, Q4 all 8 columns simultaneously, Q5 low-selectivity sort, Q6 2-char trigram trap `%ma%`).
* **Side-by-Side Engine Race:** fires your current filter in parallel across all online engines and ranks the live podium with match counts.
* **SQL / DSL & `EXPLAIN` Inspector:** displays the exact query executed by the selected engine and its execution plan.
* **Query Cache Toggle (60s):** toggle the L1 Caffeine + L2 Valkey query cache on/off to compare raw DB latency against sub-millisecond cached hits.
* **Streaming CSV Export:** streams up to 100,000 filtered rows directly to a `.csv` download.

### 2. `Ingestion Studio` (`IngestionTab.tsx`)
* **Full Pipeline Configurator:** preset or custom seed list, combinatorial variants per seed, batch size (≤100), Virtual Thread concurrency, max API QPS, simulated latency, and HTTP `429` error rate.
* **Multi-Engine Fan-Out:** ingest simultaneously into one or multiple online engines.
* **Live SSE Telemetry (`EventSource`):** animated 6-stage pipeline ribbon, progress bar, real-time throughput (`rows/s`), 30-day cache savings, `429` retry count, DLQ count, and scrolling event log.

### 3. `Benchmark Colosseum` (`BenchmarkTab.tsx`)
* **Executive View (Business-Friendly):** weighted 0–100 **Radar Chart**, traffic-light **Executive Scorecard** with UX wait-time perception labels (`<100 ms Instant`), plain-language recommendation cards, and an **Interactive Scale Cost Projector** (slider from 2M to 100M rows projecting cloud disk GB and readiness minutes).
* **Technical View:** stacked bulk load vs. index build bars, disk vs. peak RAM chart, Q1–Q9 latency chart with **Warm p50 / Warm p95 / Cold** and **Linear / Log** toggles, and a full **Heatmap Matrix** with exact match counts.
* **Historical Run Comparison:** switch between committed runs (e.g., `colosseum-5m` vs. `colosseum-2m`).

---

## Development & Production Build

### With local Node / npm
```bash
cd frontend
npm install
npm run dev      # http://localhost:5173 (proxies /api -> http://localhost:8080)
npm run build    # TypeScript check + production bundle in dist/
```

### Without local npm (via Docker)
```bash
# Production build using Node 20 Alpine
docker run --rm -u "$(id -u):$(id -g)" -v "$PWD/frontend:/app" -w /app -e HOME=/tmp \
  node:20-alpine sh -c "npm install && npm run build"

# Run production Nginx container on http://localhost:3000 (from repo root)
docker compose --profile ui up -d --build
# Custom backend port (e.g. 8081):
BACKEND_PORT=8081 docker compose --profile ui up -d --build
```
