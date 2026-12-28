# Search Nightmare

> **8 años después. 8 columnas de texto filtrables. 6 motores de bases de datos. 1 arena.**

`search-nightmare` nace de una historia real de ingeniería: una aplicación de análisis de marketing construida hace 8 años que recibía listas enormes de palabras clave, las enviaba por lotes a la API de Google Ads mediante RabbitMQ y almacenaba millones de combinaciones resultantes en una tabla SQL con **8 columnas de texto filtrables simultáneamente** (`LIKE '%...%'`), haciendo los índices inmanejables.

Este repositorio es la **revancha completa en 2026**: una aplicación *full-stack* moderna con **módulos independientes** (`backend/` en Java 21 + Spring Boot 3.4 y `frontend/` en React 18 + TypeScript + Vite), un **pipeline de ingesta asíncrono de nivel producción** y un **coliseo de benchmarks aislado** que enfrenta **6 arquitecturas de almacenamiento distintas** sobre millones de filas reales.

---

## Arquitectura del Sistema

```mermaid
flowchart LR
    UI["Frontend SPA\n(React + TS + Vite + Recharts)"] -->|REST / SSE| API["Backend Java 21\n(Spring Boot 3.4 · Virtual Threads)"]

    subgraph Ingestion["Pipeline de Ingesta Asíncrono"]
        API --> SPL["Seed Splitter\n& Deduplicación"]
        SPL --> CACHE["Caché 2 Niveles (30d)\nL1 Caffeine + L2 Valkey"]
        SPL -->|Lotes ≤100 seeds| RMQ["RabbitMQ 4\nQueue + DLQ"]
        RMQ --> WRK["Workers Virtual Threads\nToken Bucket + 429 Backoff"]
        WRK -->|HTTP POST| MOCK["Mock Google Ads API\nLatencia + 429 simulados"]
        WRK --> BUF["Micro-Batch Flusher\n(bloques de 15k filas)"]
    end

    subgraph Colosseum["6 Motores vía SearchEngineAdapter SPI"]
        BUF --> PG["PostgreSQL 17\npg_trgm GIN + Partitioning"]
        BUF --> PDB["PostgreSQL + ParadeDB\nBM25 (Rust Tantivy)"]
        BUF --> CH["ClickHouse\nMergeTree + ngrambf_v1"]
        BUF --> OS["OpenSearch 2.18\nWildcard Trigram Index"]
        BUF --> MEILI["Meilisearch 1.12\nLMDB + CONTAINS"]
        BUF --> DUCK["DuckDB + Parquet\nEmbebido en JVM (ZSTD)"]
    end
```

---

## Resultados Reales del Coliseo (2.000.000 de filas · 813,2 MB CSV)

Ejecutado en contenedores Docker **aislados de uno en uno** con límites idénticos (**6 GB RAM / 8 CPUs**) sobre Linux (16 host CPUs, 32 GB RAM, Java 21). Dataset determinista con distribución Zipfiana realista de marketing.

Ver informe completo con cold/warm p95 y verificación exacta de conteos en [`benchmarks/BENCHMARK_REPORT.md`](./benchmarks/BENCHMARK_REPORT.md).

### Resumen Visual (Listo para Negocio y Dirección)

![Cuadro de Mando Ejecutivo](./benchmarks/charts/04-executive-scorecard.svg)

![Tiempo de Espera del Analista](./benchmarks/charts/01-analyst-wait-time.svg)

![Coste de Almacenamiento y Proyección](./benchmarks/charts/02-storage-cost-scale.svg)

![Tiempo hasta Datos Listos](./benchmarks/charts/03-time-to-ready.svg)

### 1. Ingesta Masiva, Indexado, Disco y Memoria

| Motor | Arquitectura | Carga Bulk | Throughput | Index Build | Total Ready | Disco Total | Pico RAM |
| :--- | :--- | ---: | ---: | ---: | ---: | ---: | ---: |
| **DuckDB + Parquet** | OLAP Embebido (ZSTD) | 2,08 s | **959.693 r/s** | 0,00 s | **2,08 s** | **90,4 MB** | 3.298 MB |
| **ClickHouse 24.12** | Columnar (`MergeTree`) | 2,25 s | 889.680 r/s | 9,17 s | **11,42 s** | **107,1 MB** | 1.710 MB |
| **PostgreSQL + ParadeDB** | Relacional + BM25 (Rust) | 5,83 s | 342.877 r/s | 10,57 s | **16,41 s** | 1.239,2 MB | **964 MB** |
| **PostgreSQL 17 (`pg_trgm`)** | Relacional + 8× GIN | 7,44 s | 268.709 r/s | 70,75 s | 78,19 s | 2.279,5 MB | 2.045 MB |
| **OpenSearch 2.18** | Índice Invertido (`wildcard`) | 93,81 s | 21.321 r/s | 1,59 s | 95,40 s | 1.500,8 MB | 3.918 MB |
| **Meilisearch 1.12** | Buscador LMDB (`CONTAINS`) | 16,69 s | 119.839 r/s | 90,85 s | 107,54 s | **7.607,7 MB** | 2.120 MB |

### 2. Matriz de Latencias — Warm p50 (ms)

| Consulta | Escenario | Postgres `pg_trgm` | ParadeDB BM25 | ClickHouse | OpenSearch | Meilisearch | DuckDB Parquet |
| :--- | :--- | ---: | ---: | ---: | ---: | ---: | ---: |
| **Q1** | 1 columna selectiva (`landing_url` ~1%) | 55,4 ms | 22,4 ms | 109,4 ms | 990,6 ms | **7,2 ms** | 245,4 ms |
| **Q2** | 3 columnas reales (`running`+`madrid`+`nike`) | 113,6 ms | **22,6 ms** | 101,2 ms | 907,6 ms | 64,0 ms | 258,2 ms |
| **Q3** | 5 columnas simultáneas (acentos + `_`) | 164,7 ms | **37,6 ms** | 121,1 ms | 404,1 ms | 76,6 ms | 316,3 ms |
| **Q4** | **TODAS las 8 columnas a la vez** (41 hits) | 147,5 ms | **37,2 ms** | 107,0 ms | 42,8 ms | 97,9 ms | 288,9 ms |
| **Q5** | Baja selectividad + `ORDER BY vol DESC` | **16,8 ms** | 23,6 ms | 122,8 ms | 144,7 ms | 73,2 ms | 202,5 ms |
| **Q6** | Subcadena corta de 2 chars (`%ma%`) | 16,9 ms | 18,4 ms | 119,8 ms | 122,2 ms | **3,4 ms** | 179,9 ms |
| **Q7** | `COUNT(*)` exacto amplio (39.797 hits) | 215,8 ms | 25,7 ms | 65,6 ms | **4,3 ms*** | 70,0 ms† | 179,3 ms |
| **Q8** | Analítica `AVG(cpc)` + `SUM(vol)` (76.522 hits) | 146,8 ms | 39,6 ms | 51,0 ms | **6,5 ms*** | N/A | 153,7 ms |
| **Q9** | Paginación profunda (`OFFSET 5000`) | 46,8 ms | 66,1 ms | 164,8 ms | 1.122,9 ms | **24,8 ms** | 203,7 ms |

> \* OpenSearch cachea agresivamente queries `size: 0` en caliente (en frío Q7 tardó **1.970 ms** y Q8 **5.381 ms**).
> † Meilisearch recorta los conteos exactos al límite `maxTotalHits` (`20.000+` en lugar de `39.797`) y no soporta agregaciones SQL (`AVG`/`SUM`).

---

## Conclusiones de Ingeniería (Qué elegiría en producción)

1. **Si quieres quedarte con una sola base de datos y usar JDBC estándar (Java/Spring):**
   * **PostgreSQL + ParadeDB (`pg_search` BM25)** ha sido la **gran sorpresa del benchmark**: con el mismo protocolo PostgreSQL que ya conoces, indexó 2M de filas **4,8x más rápido** que `pg_trgm` (16,4s vs 78,2s), ocupó **4,2x menos en índices** (321 MB vs 1,36 GB), fue el que **menos RAM consumió** (964 MB) y ganó en **Q2, Q3 y Q4 (37,2 ms filtrando las 8 columnas a la vez)** con exactamente el mismo conteo de filas.
   * **PostgreSQL 17 puro (`pg_trgm` GIN)** sigue siendo muy viable con particionamiento + `COPY` + construcción paralela de índices + B-Tree de ordenación, pero el coste en tiempo de indexado y disco (2,28 GB para 813 MB de CSV) se nota rápido al crecer.
2. **Si el volumen escala a decenas o cientos de millones de filas:**
   * **ClickHouse** juega en otra liga en compresión (**107 MB en disco — 21x menos que Postgres y 71x menos que Meilisearch**), velocidad de carga (890k filas/s) y estabilidad analítica (51 ms en Q8 sin depender de caché).
3. **Si cada análisis de marketing es un proyecto independiente:**
   * **DuckDB + Parquet** embebido en Java consigue **90,4 MB en disco**, **2 segundos** de carga y ~200 ms por consulta **sin mantener ningún servidor de base de datos**.
4. **Por qué evitar Meilisearch (y tener cuidado con OpenSearch) para tablas analíticas de millones de filas:**
   * **Meilisearch** disparó el disco hasta **7,61 GB** (LMDB) para solo 2M de filas, fue el más lento en terminar de indexar (107s), recorta conteos exactos y carece de agregaciones `AVG/SUM`.
   * **OpenSearch** brilla en intersecciones de 8 columnas (42,8 ms) pero exige mucha RAM (3,9 GB) y sufre en ordenaciones sobre *wildcards* amplios (~1s).

---

## Estructura del Repositorio

```text
search-nightmare/
├── backend/              # Módulo independiente Java 21 + Spring Boot 3.4 (ver backend/README.md)
├── frontend/             # Módulo independiente React 18 + TS + Vite (ver frontend/README.md)
├── benchmarks/           # Metodología, resultados JSON y BENCHMARK_REPORT.md (ver benchmarks/README.md)
├── docker/               # Configuración optimizada de PostgreSQL
├── scripts/              # Orquestador aislado multi-motor (run-benchmarks.sh)
├── data/                 # Datasets CSV / Parquet generados localmente (en .gitignore)
└── docker-compose.yml    # Perfiles aislados: rabbitmq, valkey, postgres, paradedb, clickhouse, opensearch, meilisearch, ui
```

Documentación detallada por módulo:
* [Backend (`backend/README.md`)](./backend/README.md) — Arquitectura Java 21, RabbitMQ + DLQ, Caché L1/L2 Valkey, SPI de 6 motores y API REST.
* [Frontend (`frontend/README.md`)](./frontend/README.md) — 8-Col Explorer, Side-by-Side Race, Ingestion Studio (SSE) y Benchmark Colosseum.
* [Benchmarks (`benchmarks/README.md`)](./benchmarks/README.md) — Metodología, catálogo Q1–Q9 y cómo reproducir a 2M / 5M / 10M filas.

---

## Arranque Rápido

### 1. Levantar infraestructura base (PostgreSQL + RabbitMQ + Valkey)
```bash
docker compose --profile app up -d
# Opcional: añadir ClickHouse o ParadeDB para carreras en vivo en el Explorer
docker compose --profile clickhouse --profile paradedb up -d
```

### 2. Arrancar Backend (Java 21)
```bash
cd backend
./mvnw spring-boot:run
# API disponible en http://localhost:8080
```

### 3. Arrancar Frontend (módulo independiente)
```bash
# Opción A: desarrollo local con Vite (http://localhost:5173)
cd frontend && npm install && npm run dev

# Opción B: contenedor Nginx en producción (http://localhost:3000)
docker compose --profile ui up -d --build
```

### 4. Reproducir los Benchmarks Completos (6 motores aislados)
```bash
# 2 millones de filas (por defecto) o 5 / 10 millones
./scripts/run-benchmarks.sh 2000000
```
