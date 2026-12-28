# Arquitectura, Funcionamiento Interno y Pros/Contras

Este documento explica **cómo funciona cada pieza por dentro** en `search-nightmare`, junto con una comparativa honesta de **pros, contras y criterios de decisión** tanto para los **6 motores de almacenamiento** como para el **pipeline de ingesta y caché**.

---

## 1. Cómo funciona cada motor por dentro (Pros y Contras)

Todos los motores almacenan el mismo esquema (`id`, `analysis_id`, **8 columnas de texto filtrables** y **4 métricas numéricas**) y compiten bajo los mismos límites aislados (**6 GB RAM / 8 CPUs**).

### 1.1. ClickHouse 24.12 (`MergeTree` + `LowCardinality` + `ngrambf_v1`)
* **Cómo funciona por dentro:** Almacenamiento **columnar** en disco: cada columna se guarda por separado comprimida con `ZSTD(3)` y codificación por diccionario (`LowCardinality(String)`) para textos repetitivos (`brand`, `geo_target`, `campaign_tag`). Los datos se dividen en gránulos de 8.192 filas; los índices secundarios `ngrambf_v1` son filtros de Bloom de 3-gramas que permiten descartar bloques enteros sin leerlos cuando una subcadena no aparece. Al hacer `GROUP BY` o `AVG/SUM`, solo lee las columnas tocadas en vectorización SIMD.
* **Pros:**
  * Compresión brutal (**265,7 MB** para 5M de filas; **20x menos** que PostgreSQL `pg_trgm` y **74x menos** que Meilisearch).
  * Ingesta rapidísima (**922k filas/s**, carga + 8 índices en **12,7 s**).
  * Escala de forma prácticamente lineal a decenas o cientos de millones de filas.
  * Analítica (`COUNT`, `AVG`, `SUM`) nativa y ultrarrápida sin depender de cachés calientes.
* **Contras:**
  * No es una base de datos transaccional OLTP (actualizaciones/borrados fila a fila son costosos; está pensada para inserciones masivas y borrado por partición).
  * Requiere mantener **una segunda base de datos** aparte de tu PostgreSQL transaccional (usuarios, permisos, pagos).
  * En consultas de baja selectividad o paginación profunda (`OFFSET 5000`), es algo más lento que un B-Tree o BM25 en 5M de filas (~240–370 ms).
* **Cuándo elegirlo:** Cuando el volumen histórico apunta a **20M–500M+ de filas**, la analítica pesa mucho o los costes de disco en la nube son críticos.

---

### 1.2. PostgreSQL + ParadeDB (`pg_search` BM25 / Rust Tantivy)
* **Cómo funciona por dentro:** Es **PostgreSQL estándar** con la extensión `pg_search`, que integra el motor de búsqueda **Tantivy** (escrito en Rust, arquitectura estilo Lucene) directamente dentro del motor de Postgres y con soporte transaccional MVCC. Crea un único índice invertido BM25 cubriendo las 8 columnas de texto + métricas. En nuestras consultas usa `col @@@ pdb.regex('.*valor.*')` para hacer coincidencia exacta de subcadenas incluso dentro de tokens con guiones bajos (`Q4_2026_SEM_Mobile`) o URLs.
* **Pros:**
  * **Una sola base de datos** y el mismo driver **JDBC de PostgreSQL** que ya conoces (cero sincronización entre sistemas, transacciones ACID reales).
  * **Rey absoluto de la latencia interactiva a 5M de filas:** **27,5 ms** en 3 columnas, **47,0 ms** filtrando las **8 columnas a la vez** y **25,2 ms** en `COUNT(*)` exacto.
  * Construye el índice **4,9x más rápido** (35,7 s vs 174 s) y ocupa **3,9x menos índice** (790 MB vs 3,07 GB) que 8 índices GIN `pg_trgm`.
  * Combina búsqueda de texto + `JOIN`s + `AVG/SUM` en SQL estándar.
* **Contras:**
  * Los datos de la tabla siguen en formato orientado a filas de PostgreSQL (**3,01 GB** totales en disco a 5M filas, ~11x más que ClickHouse).
  * Hay que cuidar la tokenización y el operador (`pdb.regex` vs `@@@` simple) para que códigos con `_` o URLs coincidan exactamente como `ILIKE '%...%'`.
  * Extensión más joven que `pg_trgm` nativo (requiere imagen ParadeDB o instalar la extensión).
* **Cuándo elegirlo:** La **mejor opción "todo en uno"** para equipos Java/Spring + PostgreSQL con volúmenes de entre **1M y ~30–50M de filas** donde la fluidez de la UI interactiva es prioritaria.

---

### 1.3. PostgreSQL 17 Puro (`pg_trgm` GIN + Particionamiento + `COPY`)
* **Cómo funciona por dentro:** La extensión nativa `pg_trgm` trocea cada texto en trigramas (bloques de 3 letras, ej. `"madrid"` → `"  m"`, `" ma"`, `"mad"`, `"adr"`, `"dri"`, `"rid"`, `"id "`) y los guarda en 8 índices invertidos **GIN**. Cuando ejecutas `WHERE col1 ILIKE '%a%' AND col2 ILIKE '%b%'`, Postgres intersecta los *bitmaps* de cada índice GIN (`BitmapAnd`) y luego va al *heap* a verificar las filas candidatas. Además, particionamos por `analysis_id`, cargamos con `COPY` nativo, construimos 4 índices GIN en paralelo y añadimos un B-Tree `(search_volume DESC, id DESC)` para consultas Top-N.
* **Pros:**
  * **Cero dependencias externas ni extensiones de terceros:** viene de serie en cualquier PostgreSQL gestionado (RDS, Cloud SQL, Supabase, Neon).
  * Excelente en consultas Top-N de baja selectividad (`Q5 = 14,3 ms`, `Q6 = 27,9 ms`, `Q9 = 41,2 ms`) gracias al índice B-Tree de ordenación.
  * Consumo de RAM muy contenido (**2,45 GB** a 5M filas).
* **Contras:**
  * **Construcción de índices lenta:** **174 segundos** (casi 3 minutos) para crear los 8 GIN en 5M de filas (y si insertas con los índices ya creados, la escritura se desploma).
  * **Explosión de tamaño de índices:** **3,07 GB solo en índices** (total **5,37 GB** para un CSV de 2,03 GB).
  * **Conteos amplios lentos:** `COUNT(*)` sobre 98k filas tarda **520 ms** (874 ms en frío) porque Postgres debe comprobar la visibilidad MVCC de cada fila en el *heap*.
  * **Punto ciego en <3 caracteres:** términos de 1–2 letras (`%ma%`) no aprovechan los trigramas.
* **Cuándo elegirlo:** Si estás limitado a un PostgreSQL gestionado estándar sin poder instalar ParadeDB ni añadir otro motor, y tus tablas/particiones activas no superan los ~2–5M de filas.

---

### 1.4. DuckDB + Parquet (Embebido en JVM vía JDBC)
* **Cómo funciona por dentro:** No hay ningún servidor corriendo. DuckDB corre **dentro del propio proceso Java** leyendo directamente un fichero columnar `.parquet` comprimido con `ZSTD`. Al ejecutar `SELECT ... FROM read_parquet(...)`, lanza un motor vectorizado multihilo (8 hilos) que descomprime solo las columnas necesarias al vuelo y aprovecha estadísticas *min/max* por *row group*.
* **Pros:**
  * **Infraestructura cero:** no hay contenedores, ni backups de BD, ni conexiones de red; el dataset completo de 5M de filas es un único archivo de **225,7 MB**.
  * **Velocidad de generación/carga imbatible:** **6,85 s** de CSV a Parquet ZSTD, **0 s** de indexación.
  * Perfecto para arquitectura **S3/R2 + Parquet por proyecto**: cada cliente/estudio es un archivo aislado.
* **Contras:**
  * Sin índices invertidos de texto: cada `ILIKE '%...%'` escanea la columna completa en paralelo (~300–590 ms a 5M de filas; a 50M filas ya se iría a varios segundos).
  * Consume RAM dentro de tu propia JVM/proceso (**5,59 GB RSS** en pico a 5M filas).
  * Pensado para lectura analítica / reemplazo de archivos, no para escrituras concurrentes de muchos usuarios a la vez.
* **Cuándo elegirlo:** Cuando cada análisis de marketing es independiente (1–3M de filas por estudio) y quieres **coste de infraestructura casi cero** almacenando los estudios en Object Storage (S3/R2).

---

### 1.5. OpenSearch 2.18 (Índice Invertido con campos `wildcard`)
* **Cómo funciona por dentro:** Basado en Apache Lucene. Mapeamos las 8 columnas con el tipo especializado `wildcard`, que construye internamente un índice invertido de trigramas optimizado para consultas `*subcadena*` (`case_insensitive: true`), verificando después los candidatos con un autómata de estados finitos. También dispone de una *Shard Request Cache* muy agresiva para consultas `size: 0` (conteos y agregaciones repetidas).
* **Pros:**
  * Muy fuerte cuando filtras **muchas columnas a la vez** (`Q4` con las 8 columnas: **79,0 ms** a 5M filas) porque la intersección de listas de Lucene reduce enseguida el conjunto candidato.
  * Agregaciones y conteos repetidos en caliente prácticamente instantáneos (**4–6 ms** gracias a su caché interna).
  * Ecosistema maduro para escalado horizontal en clúster (sharding distribuido) y búsqueda *full-text* avanzada (sinónimos, *fuzziness*, *scoring*).
* **Contras:**
  * **Ingesta lenta:** **238 segundos** (~4 min) para 5M de documentos (`21k docs/s`).
  * **Alto consumo de RAM:** **5,09 GB** (JVM heap + page cache de Lucene).
  * **Latencia muy alta en `wildcard` amplios ordenados y en frío:** `Q1/Q2 > 2,2 s`, `Q8` en frío **13,9 s** (el autómata tiene que verificar cientos de miles de candidatos).
  * Requiere mantener una infraestructura pesada y sincronizarla con tu BD principal.
* **Cuándo elegirlo:** Si ya operas un clúster OpenSearch/Elasticsearch corporativo y necesitas búsqueda *full-text* avanzada, *scoring* por relevancia o escalado multi-nodo horizontal, usando analizadores `ngram`/tokenizados en lugar de `wildcard` puros para campos muy consultados.

---

### 1.6. Meilisearch 1.12 (LMDB + `containsFilter`)
* **Cómo funciona por dentro:** Motor escrito en Rust pensado para experiencia *search-as-you-type* (<50 ms con tolerancia a erratas). Usa **LMDB** (ficheros mapeados en memoria) precalculando estructuras extensas de prefijos y filtros. Habilitamos `containsFilter: true` para poder filtrar simultáneamente con `CONTAINS` sobre las 8 columnas.
* **Pros:**
  * Latencias fulgurantes en búsquedas puntuales (`Q1 = 11,3 ms`, `Q6 = 4,3 ms`, `Q9 = 49,2 ms`) y gran experiencia de usuario en buscadores de catálogo.
  * API HTTP muy sencilla de integrar.
* **Contras (confirmados empíricamente a 5M filas):**
  * **Explosión extrema de disco:** **19,22 GB (19.678 MB)** para un CSV de 2,03 GB (**87x más que DuckDB**, **74x más que ClickHouse**). Proyectado a 50M filas rondaría los **~192 GB** de disco/LMDB.
  * **Indexación más lenta del coliseo:** **339 segundos** (5m 39s) y necesitó subir `ulimit nofile` a `65536` para no fallar con `too_many_open_files`.
  * **Sin agregaciones analíticas (`AVG`/`SUM`):** Q8 no está soportada nativamente.
  * **Conteos recortados:** limita los totales exactos a `maxTotalHits` (`20.000+` en vez de `98.857`).
* **Cuándo elegirlo:** Para buscadores instantáneos de e-commerce, documentación o catálogos SaaS de **<1M de documentos** donde buscas relevancia + tolerancia a erratas, **no** para tablas analíticas de millones de filas con 8 filtros `LIKE` y métricas `AVG/SUM`.

---

## 2. Arquitectura de Ingesta y Caché: Decisiones, Pros y Contras

### 2.1. Flujo completo de ingesta paso a paso

```mermaid
sequenceDiagram
    actor User as Analista (Frontend)
    participant API as Backend Java 21
    participant Cache as Caché L1 Caffeine + L2 Valkey (30d)
    participant RMQ as RabbitMQ (Queue + DLQ)
    participant Worker as Workers (Virtual Threads)
    participant Ads as Mock Google Ads API
    participant DB as Motor Destino (COPY / Bulk)

    User->>API: POST /api/ingestion/jobs (lista seeds + config)
    User-->>API: GET /events (suscripción SSE en vivo)
    API->>API: Normaliza y deduplica seeds de entrada
    API->>Cache: Consulta seeds cacheadas (TTL 30 días)
    Cache-->>API: Devuelve hits (0 llamadas a la API externa)
    API->>RMQ: Publica seeds restantes en lotes ≤100 msgs
    loop Por cada lote (concurrencia N Virtual Threads)
        Worker->>RMQ: Consume mensaje (manual ACK)
        Worker->>Worker: Adquiere token (TokenBucketRateLimiter)
        Worker->>Ads: POST /keywords:generate (≤100 seeds)
        alt HTTP 429 / 503
            Worker->>Worker: Exponential Backoff + Jitter (hasta 5 intentos)
            Note over Worker,RMQ: Si agota reintentos -> NACK -> ingestion.dlq
        else HTTP 200
            Worker->>Cache: Guarda expansión por seed (30d)
            Worker->>Worker: Acumula en Micro-Batch Buffer (15.000 filas)
            Worker->>RMQ: basicAck
        end
    end
    Worker->>DB: Bulk Flush nativo (COPY / HTTP CSV / _bulk)
    API->>DB: Construcción diferida de índices (opcional)
    API-->>User: SSE status=COMPLETED + métricas finales
```

### 2.2. ¿Por qué RabbitMQ y qué alternativas existen?

| Tecnología | Pros | Contras | Cuándo usarla en este problema |
| :--- | :--- | :--- | :--- |
| **RabbitMQ 4 (elegido aquí)** | Ligero (~150 MB RAM), perfecto para *work queues* con ACK por lote, `prefetch` y Dead Letter Queue nativa. Evolución directa de la app original. | No gestiona pausas de días ni estado complejo de workflows por sí solo (tienes que llevar el progreso en tu app/BD). | Cuando los jobs duran minutos/pocas horas y quieres desacoplar lotes de 100 palabras con reintentos y DLQ sin sobrecargar infraestructura. |
| **Temporal** | Ejecución durable: si agotas la cuota diaria de Google Ads a mitad de 50M palabras, puede dormir hasta mañana y reanudar exactamente en el lote #4.321. | Añade más infraestructura (servidor Temporal + su propia BD + curva de aprendizaje). | **Mejor opción en producción enterprise** para jobs largos (horas/días) con cuotas diarias estrictas y múltiples pasos dependientes. |
| **Kafka / Redpanda** | Throughput extremo, *replay* de eventos y *fan-out* a múltiples consumidores independientes a distinto ritmo. | Overkill para colas simples de tareas con ACK individual; gestión de DLQ y reintentos con backoff más verbosa. | Solo si necesitas un *event log* persistente consumido por varios microservicios distintos (analítica, ML, facturación). |
| **Valkey / Redis Streams** | Reutilizas la misma instancia de Valkey que ya usas para la caché L2 (menos contenedores). | Garantías de durabilidad y gestión de DLQ menos cómodas que RabbitMQ o Temporal. | Equipos muy pequeños que priorizan minimizar al máximo el número de piezas de infraestructura. |

### 2.3. Estrategia de Caché en 2 Niveles (L1 Caffeine + L2 Valkey)

1. **Caché de Deduplicación de Seeds (TTL 30 días):**
   * *Por qué:* Los volúmenes mensuales de Google Ads Keyword Planner se refrescan aproximadamente una vez al mes.
   * *Cómo funciona:* Primero consulta **L1 (Caffeine en RAM JVM)** en nanosegundos; si no está, consulta **L2 (Valkey/Redis)** compartido entre todos los workers y persistente entre reinicios. Si Valkey está apagado, degrada automáticamente a L1 sin romper la app.
   * *Impacto real:* En nuestra prueba en vivo, una segunda ingesta con las mismas 251 *seeds* pasó de **7 llamadas API (1 con retry 429)** a **0 llamadas API** (100% cache hit).
2. **Caché de Consultas del Explorer (TTL 60 segundos, opcional):**
   * *Por qué:* Cuando varios analistas filtran la misma vista o refrescan la página, evitar recomputar `COUNT(*)` y agregaciones sobre millones de filas ahorra muchísima CPU.
   * *Cómo funciona:* Clave SHA-256 de `(engineId + SearchFilter)` en L1 Caffeine + L2 Valkey. En la UI se activa/desactiva con el checkbox **Query Cache (60s)** (pasando de ~190 ms a **0,37 ms**). **Los benchmarks siempre la omiten** para medir el rendimiento real del motor.

---

## 3. Cómo funciona la aplicación (Guía de uso)

1. **Pestaña `Benchmark Colosseum`:**
   * **Vista Negocio:** pensada para perfiles no técnicos o presentaciones (Radar 0–100, semáforo ejecutivo con percepción UX `<100ms Instantáneo` y **simulador interactivo de escala** de 2M a 100M de filas).
   * **Vista Técnica:** gráficas de carga vs. indexado, disco vs. RAM, latencias Q1–Q9 con selector **Warm p50 / Warm p95 / Cold** y escala **Lineal / Log**, más matriz *heatmap* con verificación exacta de conteos.
   * Selector superior para alternar entre los runs guardados (`colosseum-5m` vs `colosseum-2m`).
2. **Pestaña `8-Col Explorer`:**
   * Selecciona cualquiera de los motores activos en la barra superior.
   * Escribe en cualquiera de los **8 filtros de texto** (debounced a 240 ms con cancelación `AbortController`) o pulsa uno de los presets *Nightmare*.
   * Pulsa **Race All Online Engines** para lanzar ese filtro en paralelo contra todos los motores encendidos y ver el podio en directo.
   * Activa **View SQL** + **EXPLAIN plan** para ver la consulta nativa y el plan de ejecución real de cada motor.
   * Pulsa **Stream CSV** para descargar hasta 100.000 filas filtradas sin saturar la memoria del servidor.
3. **Pestaña `Ingestion Studio`:**
   * Configura *seeds*, variantes por *seed*, tamaño de lote (≤100), concurrencia de Virtual Threads, latencia simulada y `%` de errores `HTTP 429`.
   * Elige uno o varios motores destino (*fan-out*) y observa el progreso, throughput (`rows/s`), reintentos `429`, DLQ y ahorro de caché en vivo vía SSE.
