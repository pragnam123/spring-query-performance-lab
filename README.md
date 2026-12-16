# spring-query-performance-lab

A hands-on Spring Boot 3 + PostgreSQL lab demonstrating three common JPA/SQL performance mistakes, their fixes, `EXPLAIN (ANALYZE, BUFFERS)` query plans, per-request SQL query counting (`X-SQL-Query-Count`), and real `k6` benchmarks on a seeded dataset of **5,000 customers, 100,000 payments, and 500,000 payment events** (fixed seed `42`).

---

## Benchmark Results

All numbers below are the **mean of 3 repeats** (10 VUs, 10s each, preceded by a 5s warm-up) run with `k6` through Docker against the containerized Spring Boot + PostgreSQL 16 stack. Raw per-run CSV data is in [results/benchmark_results.csv](results/benchmark_results.csv).

| Case | Variant | SQL Queries / Req | p50 Latency | p95 Latency | Throughput (req/s) | Speedup (p50) |
|---|---|---:|---:|---:|---:|---:|
| **1. N+1 vs DTO Projection** | Before (`/n-plus-one/slow`) | 101 | 21.82 ms | 31.15 ms | 442.88 | — |
| | After (`/n-plus-one/fixed`) | 1 | 2.85 ms | 4.84 ms | 3,113.60 | **7.7x** |
| **2. Missing Index vs Composite Index** | Before (`/index/slow`) | 1 | 49.31 ms | 69.00 ms | 194.93 | — |
| | After (`/index/fixed`) | 1 | 1.72 ms | 3.80 ms | 4,763.34 | **28.7x** |
| **3. Offset vs Keyset Pagination** *(depth 90,000)* | Before (`/pagination/slow`) | 2 | 67.38 ms | 95.90 ms | 140.85 | — |
| | After (`/pagination/fixed`) | 1 | 2.31 ms | 4.06 ms | 3,720.73 | **29.2x** |

![Latency p50 and p95 Before vs After](docs/charts/latency_p50_p95.png)

![SQL Queries per Request Before vs After](docs/charts/query_count.png)

---

## Each Problem, Fix & Trade-off

### 1. N+1 Queries vs JPQL DTO Projection
- **Cause**: Fetching 50 `Payment` entities (`1` query) and then accessing lazy `payment.getCustomer()` (up to `50` queries) and `payment.getEvents().size()` (`50` queries) inside a `@Transactional(readOnly = true)` loop produces **101 SQL queries** per HTTP request.
- **Fix**: A single JPQL constructor projection (`SELECT new com.example.querylab.dto.CustomerPaymentDto(...)`) joins `Customer` and uses a scalar subquery `(SELECT COUNT(e.id) FROM PaymentEvent e WHERE e.payment = p)` to return the identical payload in **1 SQL query** (`01_n_plus_one_after.txt`: `2.27 ms` DB execution).
- **EXPLAIN ANALYZE**: [Before](docs/explain/01_n_plus_one_before.txt) · [After](docs/explain/01_n_plus_one_after.txt)
- **Trade-offs**:
  - DTO projections are read-only; if you need to mutate entities and rely on JPA dirty checking, use `JOIN FETCH` or `@EntityGraph` instead.
  - Note: using `JOIN FETCH` on a `@OneToMany` collection combined with `Pageable` triggers Hibernate in-memory pagination (`HHH90003004`), which is why a scalar count / DTO projection is safer here.

### 2. Missing Index vs Suitable Composite Index
- **Cause**: Querying the 500,000-row `payment_events` table for the newest 50 `DISPUTE_OPENED` (~2% of rows) without an index on `(event_type, created_at DESC, id DESC)` forces PostgreSQL into a **Parallel Seq Scan + Top-N Heapsort** across ~490k filtered-out rows (`6,755` buffer hits, `17.71 ms` DB time).
- **Fix**: Adding `idx_payment_events_type_created ON payment_events (event_type, created_at DESC, id DESC)` in [V2__add_indexes.sql](src/main/resources/db/migration/V2__add_indexes.sql) lets PostgreSQL walk the B-tree directly in sort order and stop after **50 rows** (`53` buffer hits/reads, `0.39 ms` DB time, no sort node).
- **Note on live side-by-side endpoint**: So `/api/payments/index/slow` and `/api/payments/index/fixed` can run side-by-side in one live database without dropping indexes mid-request, `/index/slow` disables index scans inside its read-only transaction (`SET LOCAL enable_indexscan/bitmapscan/indexonlyscan = off`). The saved `before` `EXPLAIN ANALYZE` file physically drops and recreates the index to verify the real unindexed `Seq Scan` plan.
- **EXPLAIN ANALYZE**: [Before](docs/explain/02_missing_index_before.txt) · [After](docs/explain/02_missing_index_after.txt)
- **Trade-offs**:
  - Extra indexes consume disk/RAM and add small write overhead on `INSERT`/`UPDATE`/`DELETE`.
  - A composite index helps queries matching its leftmost prefix (`event_type`), not arbitrary column combinations.

### 3. Offset Pagination vs Keyset (Cursor) Pagination
- **Cause**: At page 1800 (`OFFSET 90000 LIMIT 50`), PostgreSQL still reads and discards the first **90,000 rows** (`90,441` buffer hits, `29.01 ms` DB time). On top of that, Spring Data's `Page<T>` runs a second `SELECT COUNT(*)` query (`6.80 ms` DB time) on every request.
- **Fix**: Keyset pagination (`WHERE (p.created_at, p.id) < (:cursorCreatedAt, :cursorId) ORDER BY p.created_at DESC, p.id DESC LIMIT 51`) uses `idx_payments_created_id` to jump straight to row 90,001 (`55` buffer hits, `0.30 ms` DB time). Requesting `size + 1` (`51`) rows determines `hasNext` without `COUNT(*)`.
- **EXPLAIN ANALYZE**: [Before](docs/explain/03_pagination_offset_before.txt) · [After](docs/explain/03_pagination_keyset_after.txt)
- **Trade-offs**:
  - Keyset pagination cannot jump arbitrarily to "Page 42" without a cursor from an earlier page, and it does not return total page count.
  - Needs a deterministic unique tie-breaker (`id`) when `created_at` has duplicate timestamps.

---

## Test Machine

- **OS**: Microsoft Windows 11 Home Single Language (`10.0.26300`)
- **CPU**: AMD Ryzen 7 7445HS (6 cores, 12 logical processors)
- **Host RAM**: 15.2 GB
- **Docker Engine**: Docker Desktop `29.10.1` (WSL2 Linux VM allocated 12 CPUs, ~7.38 GiB RAM)

---

## How to Reproduce

### Prerequisites
- Docker Desktop (or Docker Engine + Docker Compose v2)
- *(Optional for running `./mvnw` outside Docker)* Java 21

### 1. Start the Application with Docker Compose
```bash
docker compose up --build
```
On first boot, Flyway creates the schema and indexes, and `DataSeeder` deterministically inserts 5,000 customers, 100,000 payments, and 500,000 events (`seed=42`).

- **Interactive Live Lab UI**: Open `http://localhost:8080` to run side-by-side comparisons in your browser and inspect live latency, `X-SQL-Query-Count`, and payload equality.
- **Health endpoint**: `http://localhost:8080/actuator/health`.

### 2. Run the Full Benchmark Suite (EXPLAIN ANALYZE + k6 + Charts)
On Windows (PowerShell):
```powershell
.\scripts\run-benchmarks.ps1
```
On Linux / macOS:
```bash
./scripts/run-benchmarks.sh
```
This single script starts/verifies the stack, captures all 6 `EXPLAIN (ANALYZE, BUFFERS)` plans into `docs/explain/`, runs `grafana/k6` in Docker (5s warm-up + three 10s repeats per endpoint), writes `results/benchmark_results.csv`, and generates PNG charts in `docs/charts/`.

### 3. Run the Integration Tests
If Java 21 is installed locally:
```bash
./mvnw test
```
Or using Docker (identical environment to CI):
```powershell
docker run --rm `
  -v "${PWD}:/workspace" `
  -v /var/run/docker.sock:/var/run/docker.sock `
  -v querylab-m2:/root/.m2 `
  -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal `
  -w /workspace eclipse-temurin:21-jdk ./mvnw test -B
```
Tests verify seeded counts/indexes, payload equivalence across all 3 slow/fixed endpoint pairs, and fail if `/api/payments/n-plus-one/fixed` executes more than 1 SQL query.

---

## Endpoints

Every response includes `X-SQL-Query-Count`.

| Endpoint | Description |
|---|---|
| `GET /` | Interactive Live Lab UI for running side-by-side comparisons |
| `GET /api/payments/stats` | Seeded table row counts (`customers`, `payments`, `payment_events`) |
| `GET /api/payments/n-plus-one/slow?limit=50` | Lazy entity loading (`101` queries) |
| `GET /api/payments/n-plus-one/fixed?limit=50` | JPQL DTO projection (`1` query) |
| `GET /api/payments/index/slow?eventType=DISPUTE_OPENED&limit=50` | Forced sequential scan (`enable_indexscan=off`) |
| `GET /api/payments/index/fixed?eventType=DISPUTE_OPENED&limit=50` | Composite B-tree index scan |
| `GET /api/payments/pagination/slow?page=1800&size=50` | `LIMIT/OFFSET` + `COUNT(*)` (`2` queries) |
| `GET /api/payments/pagination/fixed?cursorCreatedAt=...&cursorId=...&size=50` | Keyset seek + `size + 1` check (`1` query) |

---

## Limitations

- **Single-host Docker environment**: App, PostgreSQL, and `k6` ran on the same laptop under Docker Desktop WSL2; production network latency would amplify the N+1 round-trip penalty even further.
- **Warm buffer cache**: All 100k payments and 500k events fit comfortably in PostgreSQL shared buffers / OS page cache (`shared hit`), so these measurements isolate CPU/buffer-traversal/round-trip costs rather than cold disk I/O.
- **Case 2 live toggle**: `/api/payments/index/slow` uses transaction-local planner flags (`SET LOCAL enable_indexscan/bitmapscan/indexonlyscan = off`) so both variants can be queried simultaneously; `02_missing_index_before.txt` verifies the identical plan with the index physically dropped.
- **SQL counter scope**: `SqlStatementInspector` counts Hibernate DML/DQL statements (`SELECT`/`INSERT`/`UPDATE`/`DELETE`), not connection-pool or transaction-control statements (`SET LOCAL`, `BEGIN`/`COMMIT`).

---

Built with AI assistance.
