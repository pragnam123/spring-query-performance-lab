#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
EXPLAIN_DIR="$ROOT_DIR/docs/explain"
mkdir -p "$EXPLAIN_DIR"

run_psql() {
  docker exec -i querylab-postgres psql -U querylab -d querylab -X -P pager=off
}

echo "Fetching deep-page cursor (page=1799, size=50) from running app..."
CURSOR_JSON=$(curl -fsS "http://localhost:8080/api/payments/pagination/slow?page=1799&size=50")
CURSOR_CREATED_AT=$(python3 -c "import json,sys; d=json.loads(sys.argv[1]); print(d['nextCursorCreatedAt'])" "$CURSOR_JSON")
CURSOR_ID=$(python3 -c "import json,sys; d=json.loads(sys.argv[1]); print(d['nextCursorId'])" "$CURSOR_JSON")
echo "Using cursor: created_at=$CURSOR_CREATED_AT, id=$CURSOR_ID"

run_psql <<'SQL' > "$EXPLAIN_DIR/01_n_plus_one_before.txt"
\echo '=== N+1 Query 1: Fetch latest 50 payments ==='
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, amount_cents, created_at, currency, customer_id, payment_method, reference_code, status
FROM payments
ORDER BY created_at DESC, id DESC
LIMIT 50;

\echo ''
\echo '=== N+1 Query 2 (repeated up to 50x per request): Fetch customer by id ==='
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, country, created_at, email, full_name
FROM customers
WHERE id = 1;

\echo ''
\echo '=== N+1 Query 3 (repeated 50x per request): Fetch payment_events by payment_id ==='
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, created_at, details, event_type, payment_id
FROM payment_events
WHERE payment_id = 100000;
SQL

run_psql <<'SQL' > "$EXPLAIN_DIR/01_n_plus_one_after.txt"
EXPLAIN (ANALYZE, BUFFERS)
SELECT
    p.id,
    p.reference_code,
    p.amount_cents,
    p.currency,
    p.status,
    p.created_at,
    c.id,
    c.full_name,
    c.email,
    (SELECT COUNT(e.id) FROM payment_events e WHERE e.payment_id = p.id)
FROM payments p
JOIN customers c ON c.id = p.customer_id
ORDER BY p.created_at DESC, p.id DESC
LIMIT 50;
SQL

trap 'run_psql <<< "CREATE INDEX IF NOT EXISTS idx_payment_events_type_created ON payment_events (event_type, created_at DESC, id DESC); ANALYZE payment_events;" >/dev/null' EXIT
run_psql <<'SQL' > "$EXPLAIN_DIR/02_missing_index_before.txt"
DROP INDEX IF EXISTS idx_payment_events_type_created;
ANALYZE payment_events;
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, payment_id, event_type, details, created_at
FROM payment_events
WHERE event_type = 'DISPUTE_OPENED'
ORDER BY created_at DESC, id DESC
LIMIT 50;
SQL
run_psql <<'SQL' >/dev/null
CREATE INDEX IF NOT EXISTS idx_payment_events_type_created
    ON payment_events (event_type, created_at DESC, id DESC);
ANALYZE payment_events;
SQL
trap - EXIT

run_psql <<'SQL' > "$EXPLAIN_DIR/02_missing_index_after.txt"
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, payment_id, event_type, details, created_at
FROM payment_events
WHERE event_type = 'DISPUTE_OPENED'
ORDER BY created_at DESC, id DESC
LIMIT 50;
SQL

run_psql <<'SQL' > "$EXPLAIN_DIR/03_pagination_offset_before.txt"
\echo '=== Offset Pagination Query 1: Fetch page 1800 (OFFSET 90000, LIMIT 50) ==='
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, reference_code, amount_cents, currency, status, payment_method, created_at
FROM payments
ORDER BY created_at DESC, id DESC
OFFSET 90000 LIMIT 50;

\echo ''
\echo '=== Offset Pagination Query 2: Spring Data Page total count ==='
EXPLAIN (ANALYZE, BUFFERS)
SELECT COUNT(*) FROM payments;
SQL

run_psql <<SQL > "$EXPLAIN_DIR/03_pagination_keyset_after.txt"
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, reference_code, amount_cents, currency, status, payment_method, created_at
FROM payments
WHERE (created_at, id) < ('$CURSOR_CREATED_AT'::timestamptz, $CURSOR_ID)
ORDER BY created_at DESC, id DESC
LIMIT 51;
SQL

echo "Saved all 6 EXPLAIN ANALYZE outputs to $EXPLAIN_DIR"
