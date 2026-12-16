#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RESULTS_DIR="$ROOT_DIR/results"
CSV_PATH="$RESULTS_DIR/benchmark_results.csv"
mkdir -p "$RESULTS_DIR"

echo "Ensuring Docker Compose stack is up and built..."
(cd "$ROOT_DIR" && docker compose up -d --build)

echo "Waiting for Spring Boot app to become healthy on http://localhost:8080/actuator/health..."
HEALTHY=0
for _ in $(seq 1 90); do
  if curl -fsS http://localhost:8080/actuator/health | grep -q '"UP"'; then
    HEALTHY=1
    break
  fi
  sleep 2
done
if [ "$HEALTHY" -ne 1 ]; then
  echo "Application did not become healthy in time." >&2
  exit 1
fi

echo "Capturing EXPLAIN ANALYZE outputs..."
bash "$ROOT_DIR/scripts/capture-explain.sh"

CURSOR_JSON=$(curl -fsS "http://localhost:8080/api/payments/pagination/slow?page=1799&size=50")
CURSOR_CREATED_AT=$(python3 -c "import json,urllib.parse,sys; d=json.loads(sys.argv[1]); print(urllib.parse.quote(d['nextCursorCreatedAt'], safe=''))" "$CURSOR_JSON")
CURSOR_ID=$(python3 -c "import json,sys; d=json.loads(sys.argv[1]); print(d['nextCursorId'])" "$CURSOR_JSON")

NETWORK_NAME=$(docker inspect querylab-app --format '{{range $k,$v := .NetworkSettings.Networks}}{{$k}}{{end}}' | tr -d '[:space:]')
echo "Using Docker network: $NETWORK_NAME"

echo "endpoint,case_name,variant,run_label,vus,duration_s,requests,rps,p50_ms,p95_ms,avg_ms,max_ms,query_count,error_rate" > "$CSV_PATH"

SCENARIOS=(
  "n_plus_one|slow|/api/payments/n-plus-one/slow?limit=50"
  "n_plus_one|fixed|/api/payments/n-plus-one/fixed?limit=50"
  "missing_index|slow|/api/payments/index/slow?eventType=DISPUTE_OPENED&limit=50"
  "missing_index|fixed|/api/payments/index/fixed?eventType=DISPUTE_OPENED&limit=50"
  "pagination|slow|/api/payments/pagination/slow?page=1800&size=50"
  "pagination|fixed|/api/payments/pagination/fixed?cursorCreatedAt=${CURSOR_CREATED_AT}&cursorId=${CURSOR_ID}&size=50"
)

RUNS=(
  "warmup|10|5s|5"
  "repeat_1|10|10s|10"
  "repeat_2|10|10s|10"
  "repeat_3|10|10s|10"
)

for sc in "${SCENARIOS[@]}"; do
  IFS="|" read -r CASE_NAME VARIANT ENDPOINT <<< "$sc"
  for run in "${RUNS[@]}"; do
    IFS="|" read -r RUN_LABEL VUS DURATION DURATION_SEC <<< "$run"
    SUMMARY_FILE="${CASE_NAME}_${VARIANT}_${RUN_LABEL}.json"
    echo "Running k6: case=${CASE_NAME} variant=${VARIANT} run=${RUN_LABEL} vus=${VUS} duration=${DURATION}"
    docker run --rm \
      --network "$NETWORK_NAME" \
      -v "$ROOT_DIR/k6:/scripts:ro" \
      -v "$RESULTS_DIR:/results" \
      -e "TARGET_URL=http://app:8080${ENDPOINT}" \
      -e "VUS=${VUS}" \
      -e "DURATION=${DURATION}" \
      grafana/k6 run \
      --quiet \
      --summary-export "/results/${SUMMARY_FILE}" \
      /scripts/benchmark.js

    python3 - "$RESULTS_DIR/$SUMMARY_FILE" "$ENDPOINT" "$CASE_NAME" "$VARIANT" "$RUN_LABEL" "$VUS" "$DURATION_SEC" >> "$CSV_PATH" <<'PY'
import json, sys

summary_path, endpoint, case_name, variant, run_label, vus, dur_s = sys.argv[1:]
with open(summary_path, "r", encoding="utf-8") as f:
    data = json.load(f)

def vals(m):
    return m.get("values", m)

dur = vals(data["metrics"]["http_req_duration"])
reqs = vals(data["metrics"]["http_reqs"])
failed = vals(data["metrics"]["http_req_failed"])
qcount = vals(data["metrics"]["sql_query_count"])
err_rate = failed.get("value", failed.get("rate", 0.0))

print(
    f"{endpoint},{case_name},{variant},{run_label},{vus},{dur_s},"
    f"{int(reqs['count'])},{reqs['rate']:.2f},"
    f"{dur['med']:.3f},{dur['p(95)']:.3f},{dur['avg']:.3f},{dur['max']:.3f},"
    f"{qcount['avg']:.2f},{err_rate:.4f}"
)
PY
  done
done

echo "Generating PNG charts via Docker Python + Matplotlib..."
docker run --rm \
  -v "$ROOT_DIR:/workspace" \
  -w /workspace \
  python:3.12-slim \
  bash -c "pip install -q --no-cache-dir matplotlib && python /workspace/scripts/generate-charts.py"

echo "Benchmarks complete! CSV: $CSV_PATH"
