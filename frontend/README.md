# Search Nightmare — Frontend (`frontend/`)

Aplicación web SPA independiente construida con **React 18 + TypeScript + Vite 6 + Tailwind CSS + Recharts + Lucide Icons**.

Se comunica exclusivamente vía HTTP/JSON y SSE con el módulo `backend/` (mediante proxy de Vite en desarrollo o proxy Nginx en producción).

---

## Vistas principales

### 1. `8-Col Explorer` (`ExplorerTab.tsx`)
* **Selector de motor en vivo**: cambia al instante entre PostgreSQL (`pg_trgm`), ParadeDB, ClickHouse, OpenSearch, Meilisearch y DuckDB Parquet según qué motores estén levantados.
* **8 filtros de texto independientes** con *debounce* (240 ms) y cancelación automática de peticiones en vuelo (`AbortController`) para evitar saturar el backend mientras escribes.
* **Presets "Nightmare"**: aplica en un clic consultas representativas (Q1 selectiva, Q2 3 columnas, Q4 las 8 columnas a la vez, Q5 baja selectividad + ordenación, Q6 trampa de 2 caracteres `%ma%`).
* **Side-by-Side Race**: dispara tu filtro actual en paralelo contra todos los motores online y muestra el podio de latencias y conteo de filas.
* **Inspector SQL / DSL + `EXPLAIN`**: despliega la consulta real ejecutada por cada motor y su plan de ejecución.
* **Toggle de Caché L1/L2 (60s)**: permite comparar en directo una consulta contra el motor real frente a una respuesta cacheada en Caffeine/Valkey.
* **Exportación CSV en streaming**: descarga hasta 100.000 filas filtradas directamente en streaming.

### 2. `Ingestion Studio` (`IngestionTab.tsx`)
* **Configurador completo de ingesta**: preset o lista manual de *seeds*, variantes combinatorias por *seed*, tamaño de lote (≤100), concurrencia de Virtual Threads, QPS máximos, latencia simulada y porcentaje de errores `HTTP 429`.
* **Fan-out multimotor**: permite ingestar simultáneamente en uno o varios motores activos.
* **Monitor en tiempo real vía SSE (`EventSource`)**: diagrama de las 6 fases del pipeline, barra de progreso, *throughput* (`rows/s`), ahorro de llamadas por caché de 30 días, reintentos `429`, DLQ y log de eventos en vivo.

### 3. `Benchmark Colosseum` (`BenchmarkTab.tsx`)
* **Tarjetas de ganadores**: carga + indexado más rápido, menor espacio en disco, ganador en Q4 (las 8 columnas) y ganador en Q8 (analítica).
* **Gráficos interactivos (Recharts)**:
  * Tiempo de carga masiva vs. creación de índices (barras apiladas).
  * Espacio en disco (datos + índices) vs. pico de RAM medida del contenedor.
  * Latencias Q1–Q9 con selector **Warm p50 / Warm p95 / Cold** y escala **Lineal / Logarítmica**.
* **Matriz Heatmap + Verificación Semántica**: tabla de calor con las latencias y el número exacto de coincidencias por motor (haciendo visible la diferencia entre *substring* exacto y búsqueda por tokens BM25).

---

## Desarrollo y Build

### Con Node / npm local
```bash
cd frontend
npm install
npm run dev      # http://localhost:5173 (proxy automático /api -> localhost:8080)
npm run build    # TypeScript check + bundle de producción en dist/
```

### Sin npm local (usando Docker)
```bash
# Build de producción con Node 20 Alpine
docker run --rm -u "$(id -u):$(id -g)" -v "$PWD/frontend:/app" -w /app -e HOME=/tmp \
  node:20-alpine sh -c "npm install && npm run build"

# Levantar contenedor Nginx en http://localhost:3000 (desde la raíz del repo)
docker compose --profile ui up -d --build
```
