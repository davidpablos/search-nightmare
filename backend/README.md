# Search Nightmare — Backend (`backend/`)

Backend independiente en **Java 21 + Spring Boot 3.4** que implementa:

1. **Generador combinatorio realista** de datos de marketing con distribución Zipfiana (8 columnas de texto + 4 métricas numéricas).
2. **Mock Google Ads Keyword Planner API** (`/mock-ads-api/v1/keywords:generate`) con límite real de 100 *seeds*/petición, latencia configurable e inyección de errores `429 Too Many Requests`.
3. **Pipeline de ingesta asíncrono de nivel producción**:
   - Deduplicación de entrada + **caché de 2 niveles (L1 Caffeine + L2 Valkey/Redis, TTL 30 días)** para evitar llamadas repetidas a la API.
   - Troceado en lotes (≤100 seeds/msg) publicados en **RabbitMQ 4** con cola principal (`ingestion.batches.queue`) y **Dead Letter Queue** (`ingestion.dlq`).
   - Pool de workers sobre **Java 21 Virtual Threads** con **Token Bucket Rate Limiter** y **Exponential Backoff + Jitter** ante respuestas `429`/`503`.
   - **Micro-batching en memoria** (flushes de 15.000 filas) hacia la ruta de carga masiva nativa de cada motor (`COPY`, HTTP CSV streaming, `_bulk` NDJSON).
   - Telemetría en tiempo real vía **Server-Sent Events (SSE)**.
4. **SPI unificado (`SearchEngineAdapter`)** con 6 motores de almacenamiento intercambiables:
   - `PostgresTrgmAdapter` — PostgreSQL 17, particionamiento `LIST (analysis_id)`, `CopyManager`, construcción paralela de 8 índices `GIN (gin_trgm_ops)`.
   - `ParadeDbAdapter` — PostgreSQL + `pg_search` (índice BM25 en Rust/Tantivy).
   - `ClickHouseAdapter` — ClickHouse `MergeTree` con `LowCardinality(String)`, `ZSTD(3)` e índices `ngrambf_v1`.
   - `OpenSearchAdapter` — OpenSearch 2.18 con campos `wildcard` (trigramas internos case-insensitive) + agregaciones en un solo viaje.
   - `MeilisearchAdapter` — Meilisearch 1.12 con `containsFilter` habilitado para filtrado simultáneo en las 8 columnas.
   - `DuckDbParquetAdapter` — DuckDB embebido vía JDBC leyendo Parquet comprimido con ZSTD (sin servidor externo).
5. **Harness de benchmarks reproducible** con modo CLI (`--benchmark`, `--generate-dataset`) y generación automática de JSON + reporte Markdown.

---

## Estructura de paquetes

```text
backend/src/main/java/com/searchnightmare/
├── SearchNightmareApplication.java   # Punto de entrada Web + CLI (--benchmark / --generate-dataset)
├── config/
│   └── NightmareProperties.java      # Configuración tipada (@ConfigurationProperties)
├── domain/
│   ├── EngineType.java               # Catálogo de los 6 motores y sus metadatos
│   ├── KeywordRecord.java            # Record inmutable (14 campos) + serializador CSV
│   ├── SearchFilter.java             # Filtro de 8 columnas + ordenación whitelisted segura
│   └── SearchResult.java             # Filas, conteo exacto/estimado, agregados, SQL y EXPLAIN
├── generator/
│   └── MarketingDatasetGenerator.java # Combinador determinista (SplittableRandom + Zipf)
├── mockapi/
│   └── MockGoogleAdsController.java  # Simulador Google Ads API (máx. 100 seeds, latencia, 429)
├── engine/
│   ├── SearchEngineAdapter.java      # Contrato SPI común para los 6 motores
│   ├── EngineRegistry.java           # Registro dinámico y healthcheck en vivo
│   ├── QueryResultCache.java         # Caché L1/L2 (TTL 60s) para consultas interactivas del Explorer
│   ├── CsvRecordReader.java          # Parser RFC-4180 en streaming
│   ├── PostgresTrgmAdapter.java
│   ├── ParadeDbAdapter.java
│   ├── ClickHouseAdapter.java
│   ├── OpenSearchAdapter.java
│   ├── MeilisearchAdapter.java
│   └── DuckDbParquetAdapter.java
├── ingestion/
│   ├── RabbitIngestionConfig.java    # Exchanges, queues y DLQ de RabbitMQ
│   ├── SeedDeduplicationCache.java   # Caché distribuida L1 Caffeine + L2 Valkey (30 días)
│   ├── TokenBucketRateLimiter.java   # Control global de QPS hacia la API externa
│   ├── IngestionModels.java          # DTOs de jobs y snapshots SSE
│   └── IngestionPipelineService.java # Orquestador RabbitMQ + Virtual Threads + Bulk Flusher
├── benchmark/
│   ├── BenchmarkModels.java          # Esquema JSON de resultados
│   ├── BenchmarkQueryCatalog.java    # Catálogo de las 9 consultas Q1–Q9
│   ├── DockerStatsMonitor.java       # Muestreador de pico de RAM (docker stats / VmRSS)
│   └── BenchmarkRunnerService.java   # Ejecución, percentiles (p50/p95) y generador Markdown
└── web/
    ├── WebCorsConfig.java            # CORS para el módulo frontend independiente
    ├── SearchController.java         # /api/engines, /api/search/{engine}, /race, /export CSV
    ├── IngestionController.java      # /api/ingestion/jobs, SSE /events, gestión de caché
    └── BenchmarkController.java      # /api/benchmarks/latest, /runs, /run
```

---

## Ejecución y Tests

No necesitas tener Maven instalado globalmente; el módulo incluye **Maven Wrapper (`./mvnw`)**:

```bash
cd backend

# Ejecutar tests unitarios y de integración (generador, DuckDB 9 queries, pipeline con 429 + caché)
./mvnw test

# Arrancar servidor HTTP en :8080 (requiere Java 21)
./mvnw spring-boot:run

# Empaquetar fat JAR
./mvnw package -DskipTests
```

### Modo CLI (Headless)

El mismo JAR funciona como herramienta CLI sin levantar Tomcat:

```bash
# Generar dataset determinista de 2 millones de filas
java -Xmx4g -jar target/search-nightmare-1.0.0.jar --generate-dataset --rows=2000000 --analyses=5

# Lanzar benchmark sobre uno o varios motores
java -Xmx4g -jar target/search-nightmare-1.0.0.jar \
  --benchmark \
  --engines=postgres,clickhouse \
  --rows=2000000 \
  --warm=5 \
  --run-id=mi-prueba \
  --merge
```

---

## Referencia rápida de API REST

| Método | Endpoint | Descripción |
| :--- | :--- | :--- |
| `GET` | `/api/engines` | Estado en vivo de los 6 motores, filas cargadas, MB en disco, RabbitMQ y Valkey |
| `POST` | `/api/search/{engineId}?useCache=false` | Filtrado en 8 columnas, ordenación, conteo, agregados y `EXPLAIN` opcional |
| `POST` | `/api/search/race` | Ejecuta el filtro actual en paralelo sobre **todos** los motores online |
| `POST` | `/api/search/{engineId}/export?maxRows=100000` | Descarga CSV en **streaming** sin cargar el resultado en el heap de la JVM |
| `GET` | `/api/ingestion/status` | Estado de RabbitMQ, Valkey, entradas en caché y contadores de Mock API |
| `POST` | `/api/ingestion/jobs` | Lanza un trabajo de ingesta completo (RabbitMQ + Virtual Threads + Bulk Write) |
| `GET` | `/api/ingestion/jobs/{jobId}/events` | Stream **SSE (`text/event-stream`)** con progreso, throughput y eventos en vivo |
| `POST` | `/api/ingestion/cache/clear` | Limpia la caché L1+L2 de deduplicación de seeds |
| `GET` | `/api/benchmarks/latest` | Último resultado completo del benchmark (`latest.json`) |
| `POST` | `/api/benchmarks/run` | Dispara un benchmark asíncrono sobre los motores seleccionados |
| `POST` | `/mock-ads-api/v1/keywords:generate` | API simulada de Google Ads (límite 100 seeds, latencia y 429 configurables) |
