# Search Nightmare — Benchmark Suite (`benchmarks/`)

Este directorio contiene la metodología, los resultados estructurados en JSON (`benchmarks/results/`) y el informe comparativo generado automáticamente ([BENCHMARK_REPORT.md](./BENCHMARK_REPORT.md)) para enfrentar **6 arquitecturas distintas de almacenamiento y búsqueda** bajo exactamente el mismo dataset, los mismos límites de hardware y las mismas 9 consultas de texto en 8 columnas.

---

## Metodología y Reglas de Juego

Para garantizar una comparativa justa y reproducible (sin sesgos ni "vecinos ruidosos"):

1. **Dataset determinista único**: generado una sola vez en Java 21 (`SplittableRandom(20260808L)`) con distribución realista **Zipfiana** de marketing (marcas, ciudades, URLs, códigos de campaña con guiones bajos, frases de anuncio y volumen/CPC log-normal). Nunca se usan UUIDs aleatorios porque falsean la selectividad de los índices.
2. **Aislamiento estricto por contenedor**: `scripts/run-benchmarks.sh` levanta **un solo contenedor Docker cada vez** con límites idénticos (**6 GB RAM / 8 CPUs**), ejecuta la carga masiva + indexación + batería Q1–Q9, mide almacenamiento en disco y pico de RAM (`docker stats`), guarda los resultados y detiene el contenedor antes de arrancar el siguiente.
3. **Separación de fases**: se mide de forma independiente:
   * **Bulk Load**: ingesta por la ruta nativa más rápida de cada motor (`COPY`, HTTP CSV streaming, `_bulk`, Parquet ZSTD).
   * **Index Build**: construcción/materialización de los índices secundarios (los 8 índices GIN paralelos en Postgres, índice BM25 en ParadeDB, 8 índices `ngrambf_v1` en ClickHouse, `_refresh` en OpenSearch, cola de tareas asíncronas en Meilisearch).
4. **Cold vs. Warm**: cada consulta se ejecuta **1 vez en frío** (*cold*) y **5 veces en caliente** (*warm*) para reportar `cold`, `min`, `p50`, `p95`, `avg` y `max`.
5. **Verificación de conteos (honestidad semántica)**: se registra el número de coincidencias devuelto por cada motor en cada consulta para detectar diferencias entre búsqueda por *substring* exacto (`ILIKE '%...%'` / `wildcard` / `CONTAINS`) y motores basados en tokens.
6. **Sin caché de aplicación**: el runner del benchmark llama directamente al `SearchEngineAdapter` saltándose la caché L1/L2 de la capa web.

---

## Catálogo de Consultas (Q1–Q9)

| ID | Nombre | Filtro aplicado | Qué estresa realmente |
| :--- | :--- | :--- | :--- |
| **Q1** | Selective 1-Col Substring | `landing_url` contiene `pegasus` (Top 50) | Búsqueda de subcadena muy selectiva (~1%) sobre URLs |
| **Q2** | Realistic 3-Col Filter | `keyword='running'` + `geo='madrid'` + `brand='nike'` | Caso diario real de un analista de marketing |
| **Q3** | Heavy 5-Col Simultaneous | 5 columnas de texto a la vez (incl. acentos y guiones bajos) | Intersección de múltiples índices simultáneos |
| **Q4** | Nightmare ALL 8 Columns | **Las 8 columnas de texto filtradas a la vez** | El caso extremo que inspiró el repositorio |
| **Q5** | Low-Selectivity + Sort Top 50 | `keyword='comprar'` + `geo='españa'` `ORDER BY search_volume DESC LIMIT 50` | Estrés clásico de ordenación sobre conjuntos masivos |
| **Q6** | Short 2-Char Substring | `geo_target` contiene `ma` (2 caracteres) | Punto ciego de índices basados en trigramas (<3 chars) |
| **Q7** | Broad Exact `COUNT(*)` | `keyword='ofertas'` + `campaign_tag='mobile'` | Conteo exacto sobre decenas de miles de coincidencias |
| **Q8** | Analytical Aggregation | `COUNT(*)`, `AVG(cpc_cents)`, `SUM(search_volume)` sobre 3 filtros | Capacidad analítica real (OLAP vs. buscadores puros) |
| **Q9** | Deep Pagination (`OFFSET 5000`) | `geo='españa'` + `campaign='2026'` `LIMIT 50 OFFSET 5000` | Coste de paginación profunda ordenada |

---

## Fórmula del Cuadro de Mando Ejecutivo (0–100)

Tanto el gráfico [04-executive-scorecard.svg](./charts/04-executive-scorecard.svg) como el Radar de la **Vista Negocio** en el frontend calculan cada dimensión mediante normalización logarítmica inversa frente al mejor y peor motor del run (escala `15–100`, o `0` si la operación no está soportada):

| Dimensión | Métrica base | Peso |
| :--- | :--- | :---: |
| **Filtro 8 Cols** | Latencia Warm p50 de **Q4** (las 8 columnas filtradas simultáneamente) | **25%** |
| **Ahorro Disco** | Tamaño total en disco (`data + indexes` en MB) | **22%** |
| **Analítica CPC/Vol** | Latencia **Cold** de **Q8** (`COUNT`, `AVG(cpc)`, `SUM(vol)` — en frío para no premiar falsamente cachés de query repetida) | **20%** |
| **Carga Rápida** | Tiempo total hasta estar listo (`loadTimeMs + indexBuildTimeMs`) | **20%** |
| **Eficiencia RAM** | Pico de RAM del contenedor (`docker stats` / `VmRSS`) | **13%** |

## Evolución Observada al Escalar (2M → 5M filas)

Ambos runs están guardados en `benchmarks/results/` (`colosseum-2m.json` y `colosseum-5m.json`):
* **A 2M filas:** **PostgreSQL + ParadeDB (80/100)** superaba ligeramente a **ClickHouse (78/100)**.
* **A 5M filas:** **ClickHouse (81/100)** adelanta al #1 global al mantener 265,7 MB en disco y 12,7 s de carga+índices, mientras **ParadeDB (78/100)** mantiene el liderazgo absoluto en latencia interactiva (27–47 ms en Q2/Q4 y 25 ms en `COUNT(*)`) y **Meilisearch** escala hasta 19,22 GB en disco y 339 s de indexación.

---

## Cómo reproducir o escalar a 5M / 10M filas

Desde la raíz del repositorio:

```bash
# Reproducir la comparativa completa de 2 millones de filas (todos los motores aislados)
./scripts/run-benchmarks.sh 2000000

# Subir la apuesta a 5 o 10 millones de filas
./scripts/run-benchmarks.sh 5000000 colosseum-5m

# Ejecutar solo un subconjunto de motores (ej. Postgres vs ClickHouse)
ENGINES="postgres clickhouse duckdb" ./scripts/run-benchmarks.sh 5000000 pg-vs-ch-5m
```

Los resultados se guardan automáticamente en:
* `benchmarks/results/<runId>.json` y `benchmarks/results/latest.json` (consumidos automáticamente por la pestaña **Benchmark Colosseum** del frontend, incluyendo su **Vista Ejecutiva / Negocio** con gráfico Radar y simulador de escala).
* [benchmarks/BENCHMARK_REPORT.md](./BENCHMARK_REPORT.md) (tablas completas en Markdown).
* `benchmarks/charts/*.svg` — 4 gráficas vectoriales ejecutivas regeneradas automáticamente con `python3 scripts/generate_charts.py`:
  * [04-executive-scorecard.svg](./charts/04-executive-scorecard.svg) — Puntuación global ponderada 0–100 tipo semáforo.
  * [01-analyst-wait-time.svg](./charts/01-analyst-wait-time.svg) — Tiempo de espera real del analista con zonas de percepción UX (`<100 ms` instantáneo).
  * [02-storage-cost-scale.svg](./charts/02-storage-cost-scale.svg) — Espacio en disco real + proyección a 20M de filas.
  * [03-time-to-ready.svg](./charts/03-time-to-ready.svg) — Tiempo desde llegada de datos hasta disponibilidad para el equipo.
