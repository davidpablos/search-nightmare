#!/usr/bin/env bash
set -euo pipefail

# Isolated apples-to-apples multi-engine benchmark orchestrator.
# Starts ONE engine container at a time (6GB RAM / 8 CPUs), runs load + index + Q1..Q9,
# merges results into a unified JSON & Markdown report, and stops the container cleanly.

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ROWS="${1:-2000000}"
RUN_ID="${2:-colosseum-${ROWS}-$(date +%Y%m%d-%H%M%S)}"
WARM_ITERS="${WARM_ITERS:-5}"
ENGINES="${ENGINES:-duckdb clickhouse postgres paradedb opensearch meilisearch}"

echo "======================================================================"
echo "  SEARCH NIGHTMARE — MULTI-ENGINE COLOSSEUM BENCHMARK"
echo "  Rows: $ROWS | Run ID: $RUN_ID | Warm iterations: $WARM_ITERS"
echo "  Engines: $ENGINES"
echo "======================================================================"

cd "$ROOT_DIR/backend"
echo "[1/3] Packaging backend JAR..."
./mvnw package -DskipTests -B -q
JAR_PATH="$(ls -1 target/search-nightmare-*.jar | head -n 1)"

cd "$ROOT_DIR"
echo "[2/3] Ensuring deterministic dataset ($ROWS rows)..."
java -Xmx4g -jar "$ROOT_DIR/backend/$JAR_PATH" \
  --generate-dataset \
  --rows="$ROWS" \
  --analyses=5 \
  --nightmare.data-dir="$ROOT_DIR/data" \
  --nightmare.benchmark-results-dir="$ROOT_DIR/benchmarks/results"

wait_healthy() {
  local container="$1"
  local max_wait=90
  local elapsed=0
  echo "  Waiting for $container to become healthy..."
  while [ $elapsed -lt $max_wait ]; do
    local status
    status="$(docker inspect --format='{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$container" 2>/dev/null || echo "starting")"
    if [ "$status" = "healthy" ]; then
      echo "  $container is healthy (${elapsed}s)."
      sleep 2
      return 0
    fi
    sleep 2
    elapsed=$((elapsed + 2))
  done
  echo "  WARNING: $container did not report healthy within ${max_wait}s (current: $status)"
  return 0
}

echo "[3/3] Running isolated per-engine benchmarks..."
for engine in $ENGINES; do
  echo ""
  echo "----------------------------------------------------------------------"
  echo "  ENGINE: $engine"
  echo "----------------------------------------------------------------------"

  if [ "$engine" != "duckdb" ]; then
    docker compose --profile "$engine" up -d
    wait_healthy "sn-$engine"
  fi

  java -Xmx4g -jar "$ROOT_DIR/backend/$JAR_PATH" \
    --benchmark \
    --engines="$engine" \
    --rows="$ROWS" \
    --analyses=5 \
    --warm="$WARM_ITERS" \
    --run-id="$RUN_ID" \
    --merge \
    --nightmare.data-dir="$ROOT_DIR/data" \
    --nightmare.benchmark-results-dir="$ROOT_DIR/benchmarks/results" \
    --nightmare.engines.duckdb.parquet-path="$ROOT_DIR/data/dataset.parquet" || true

  if [ "$engine" != "duckdb" ]; then
    echo "  Stopping sn-$engine to keep next engine isolated..."
    docker compose --profile "$engine" stop
  fi
done

echo ""
if command -v python3 >/dev/null 2>&1; then
  echo "Generating executive SVG charts..."
  python3 "$ROOT_DIR/scripts/generate_charts.py"
fi

echo "======================================================================"
echo "  BENCHMARK COMPLETE!"
echo "  JSON:   $ROOT_DIR/benchmarks/results/${RUN_ID}.json"
echo "  Latest: $ROOT_DIR/benchmarks/results/latest.json"
echo "  Report: $ROOT_DIR/benchmarks/BENCHMARK_REPORT.md"
echo "  Charts: $ROOT_DIR/benchmarks/charts/"
echo "======================================================================"
