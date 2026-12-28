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

## Resultados Reales del Coliseo (5.000.000 de filas · 2,03 GB CSV)

Ejecutado en contenedores Docker **aislados de uno en uno** con límites idénticos (**6 GB RAM / 8 CPUs**) sobre Linux (16 host CPUs, 32 GB RAM, Java 21). Dataset determinista con distribución Zipfiana realista de marketing.

> Tanto el run de **2 millones** (`colosseum-2m.json`) como el definitivo de **5 millones** (`colosseum-5m.json`) están guardados en `benchmarks/results/` y pueden compararse directamente desde el selector de runs en la UI web.

Ver informe completo con cold/warm p95 y verificación exacta de conteos en [`benchmarks/BENCHMARK_REPORT.md`](./benchmarks/BENCHMARK_REPORT.md).

### Resumen Visual (Listo para Negocio y Dirección)

![Cuadro de Mando Ejecutivo](./benchmarks/charts/04-executive-scorecard.svg)

![Tiempo de Espera del Analista](./benchmarks/charts/01-analyst-wait-time.svg)

![Coste de Almacenamiento y Proyección](./benchmarks/charts/02-storage-cost-scale.svg)

![Tiempo hasta Datos Listos](./benchmarks/charts/03-time-to-ready.svg)

### 1. Ingesta Masiva, Indexado, Disco y Memoria (5M filas)

| Motor | Arquitectura | Carga Bulk | Throughput | Index Build | Total Ready | Disco Total | Pico RAM |
| :--- | :--- | ---: | ---: | ---: | ---: | ---: | ---: |
| **DuckDB + Parquet** | OLAP Embebido (ZSTD) | 6,85 s | 729.501 r/s | 0,00 s | **6,85 s** | **225,7 MB** | 5.593 MB |
| **ClickHouse 24.12** | Columnar (`MergeTree`) | **5,42 s** | **921.999 r/s** | 7,29 s | **12,71 s** | **265,7 MB** | 2.604 MB |
| **PostgreSQL + ParadeDB** | Relacional + BM25 (Rust) | 15,55 s | 321.564 r/s | 35,71 s | **51,26 s** | 3.084,3 MB | 3.109 MB |
| **PostgreSQL 17 (`pg_trgm`)** | Relacional + 8× GIN | 16,76 s | 298.294 r/s | 174,01 s | 190,77 s | 5.370,6 MB | **2.455 MB** |
| **OpenSearch 2.18** | Índice Invertido (`wildcard`) | 236,81 s | 21.114 r/s | 1,22 s | 238,03 s | 3.619,1 MB | 5.092 MB |
| **Meilisearch 1.12** | Buscador LMDB (`CONTAINS`) | 37,03 s | 135.029 r/s | 301,93 s | 338,96 s | **19.677,9 MB** | 3.545 MB |

### 2. Matriz de Latencias — Warm p50 (ms) sobre 5.000.000 de filas

| Consulta | Escenario | Postgres `pg_trgm` | ParadeDB BM25 | ClickHouse | OpenSearch | Meilisearch | DuckDB Parquet |
| :--- | :--- | ---: | ---: | ---: | ---: | ---: | ---: |
| **Q1** | 1 columna selectiva (`landing_url` ~1%) | 70,7 ms | 19,6 ms | 257,7 ms | 2.416,2 ms | **11,3 ms** | 318,3 ms |
| **Q2** | 3 columnas reales (`running`+`madrid`+`nike`) | 271,0 ms | **27,5 ms** | 242,0 ms | 2.223,9 ms | 135,6 ms | 471,5 ms |
| **Q3** | 5 columnas simultáneas (acentos + `_`) | 168,5 ms | **45,4 ms** | 290,2 ms | 938,5 ms | 159,1 ms | 594,2 ms |
| **Q4** | **TODAS las 8 columnas a la vez** | 233,1 ms | **47,0 ms** | 248,2 ms | 79,0 ms | 208,6 ms | 555,5 ms |
| **Q5** | Baja selectividad + `ORDER BY vol DESC` | **14,3 ms** | 33,5 ms | 298,5 ms | 133,0 ms | 150,4 ms | 212,1 ms |
| **Q6** | Subcadena corta de 2 chars (`%ma%`) | 27,9 ms | 25,1 ms | 267,8 ms | 112,3 ms | **4,3 ms** | 192,9 ms |
| **Q7** | `COUNT(*)` exacto amplio (98.857 hits) | 520,0 ms | 25,2 ms | 145,1 ms | **4,6 ms*** | 149,7 ms† | 355,6 ms |
| **Q8** | Analítica `AVG(cpc)` + `SUM(vol)` (191.281 hits) | 323,3 ms | 69,2 ms | 110,0 ms | **6,1 ms*** | N/A | 312,1 ms |
| **Q9** | Paginación profunda (`OFFSET 5000`) | **41,2 ms** | 106,5 ms | 369,9 ms | 1.665,5 ms | 49,2 ms | 210,9 ms |

> \* OpenSearch cachea agresivamente queries `size: 0` en caliente (en frío Q7 tardó **4.917 ms** y Q8 **13.925 ms**).
> † Meilisearch recorta los conteos exactos al límite `maxTotalHits` (`20.000+` en lugar de `98.857`) y no soporta agregaciones SQL (`AVG`/`SUM`).

---

## Conclusiones de Ingeniería (Lo que revela escalar de 2M → 5M filas)

1. **ClickHouse (#1 global al escalar a 5M — 81/100):**
   * Al pasar de 2M a 5M filas, ClickHouse adelanta en puntuación global gracias a una escalabilidad fuera de serie: **5 millones de filas ocupan solo 265,7 MB en disco** (**20x menos que Postgres `pg_trgm` y 74x menos que Meilisearch**), carga + 8 índices en **12,7 s** (922k filas/s) y ejecuta analítica sin caché en **110 ms**. Es el rey indiscutible si el histórico apunta a 20M–500M de filas.
2. **PostgreSQL + ParadeDB (#2 global — 78/100, rey absoluto de latencia interactiva):**
   * Si quieres quedarte con **una sola base de datos PostgreSQL vía JDBC**, ParadeDB sigue siendo brutal a 5M de filas: **27,5 ms** en Q2 (10x más rápido que `pg_trgm`), **47,0 ms** filtrando las **8 columnas a la vez**, **25,2 ms** en `COUNT(*)` exacto (21x más rápido que `pg_trgm`), e indexa **4,9x más rápido** (35,7 s vs 174 s) con un índice **3,9x más pequeño** (790 MB vs 3,07 GB).
3. **PostgreSQL 17 puro (`pg_trgm` GIN):**
   * A 5M filas empieza a notarse el peaje de mantener 8 índices GIN: **190,8 s** en estar listo, **5,37 GB** en disco y **520 ms** en `COUNT(*)` (874 ms en frío). Sigue siendo excelente en ordenaciones Top-N (`Q5 = 14,3 ms`, `Q9 = 41,2 ms`) gracias al B-Tree compuesto.
4. **DuckDB + Parquet (embebido en Java):**
   * **225,7 MB** en disco y **6,85 s** de carga sin servidor, pero a 5M filas ya roza el techo de los 6 GB RAM (5,59 GB RSS) y latencias de ~300–590 ms en escaneos completos. Imbatible para datasets aislados por proyecto/cliente (<3M filas por fichero Parquet).
5. **Por qué evitar Meilisearch (y vigilar OpenSearch) en tablas analíticas de millones de filas:**
   * **Meilisearch** disparó el disco hasta **19,22 GB (19.678 MB)** para solo 5M filas (~192 GB proyectados a 50M), necesitó **5m 39s** para indexar, recorta conteos exactos y no soporta agregaciones `AVG/SUM`.
   * **OpenSearch** resuelve Q4 en **79 ms**, pero tarda **4 minutos** en cargar 5M docs, consume **5,09 GB RAM** y supera los **2,2–13,9 s** en wildcards ordenados o agregaciones en frío.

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
