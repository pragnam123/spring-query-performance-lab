$ErrorActionPreference = "Stop"

$RootDir = Split-Path -Parent $PSScriptRoot
$ExplainDir = Join-Path $RootDir "docs\explain"
New-Item -ItemType Directory -Force -Path $ExplainDir | Out-Null

function Run-Psql {
    param([string]$Sql)
    $Sql | docker exec -i querylab-postgres psql -U querylab -d querylab -X -P pager=off
    if ($LASTEXITCODE -ne 0) {
        throw "psql failed with exit code $LASTEXITCODE"
    }
}

Write-Host "Fetching deep-page cursor (page=1799, size=50) from running app..."
$cursorPage = Invoke-RestMethod -Uri "http://localhost:8080/api/payments/pagination/slow?page=1799&size=50"
$cursorCreatedAt = $cursorPage.nextCursorCreatedAt
$cursorId = $cursorPage.nextCursorId
if (-not $cursorCreatedAt -or -not $cursorId) {
    throw "Failed to obtain deep-page cursor from /api/payments/pagination/slow?page=1799&size=50"
}
Write-Host "Using cursor: created_at=$cursorCreatedAt, id=$cursorId"

Write-Host "Capturing 01_n_plus_one_before.txt..."
$sql1Before = @"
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
"@
(Run-Psql $sql1Before) | Out-File -Encoding utf8 (Join-Path $ExplainDir "01_n_plus_one_before.txt")

Write-Host "Capturing 01_n_plus_one_after.txt..."
$sql1After = @"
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
"@
(Run-Psql $sql1After) | Out-File -Encoding utf8 (Join-Path $ExplainDir "01_n_plus_one_after.txt")

Write-Host "Capturing 02_missing_index_before.txt (dropping idx_payment_events_type_created temporarily)..."
$sql2Before = @"
DROP INDEX IF EXISTS idx_payment_events_type_created;
ANALYZE payment_events;
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, payment_id, event_type, details, created_at
FROM payment_events
WHERE event_type = 'DISPUTE_OPENED'
ORDER BY created_at DESC, id DESC
LIMIT 50;
"@
try {
    (Run-Psql $sql2Before) | Out-File -Encoding utf8 (Join-Path $ExplainDir "02_missing_index_before.txt")
} finally {
    Write-Host "Recreating idx_payment_events_type_created..."
    $recreateSql = @"
CREATE INDEX IF NOT EXISTS idx_payment_events_type_created
    ON payment_events (event_type, created_at DESC, id DESC);
ANALYZE payment_events;
"@
    Run-Psql $recreateSql | Out-Null
}

Write-Host "Capturing 02_missing_index_after.txt..."
$sql2After = @"
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, payment_id, event_type, details, created_at
FROM payment_events
WHERE event_type = 'DISPUTE_OPENED'
ORDER BY created_at DESC, id DESC
LIMIT 50;
"@
(Run-Psql $sql2After) | Out-File -Encoding utf8 (Join-Path $ExplainDir "02_missing_index_after.txt")

Write-Host "Capturing 03_pagination_offset_before.txt..."
$sql3Before = @"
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
"@
(Run-Psql $sql3Before) | Out-File -Encoding utf8 (Join-Path $ExplainDir "03_pagination_offset_before.txt")

Write-Host "Capturing 03_pagination_keyset_after.txt..."
$sql3After = @"
EXPLAIN (ANALYZE, BUFFERS)
SELECT id, reference_code, amount_cents, currency, status, payment_method, created_at
FROM payments
WHERE (created_at, id) < ('$cursorCreatedAt'::timestamptz, $cursorId)
ORDER BY created_at DESC, id DESC
LIMIT 51;
"@
(Run-Psql $sql3After) | Out-File -Encoding utf8 (Join-Path $ExplainDir "03_pagination_keyset_after.txt")

Write-Host "Saved all 6 EXPLAIN ANALYZE outputs to $ExplainDir"
