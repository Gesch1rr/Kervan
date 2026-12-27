# Load tests

k6 scripts that exercise the API through nginx in front of N app replicas (`compose.scale.yaml`), against a database seeded with 100k users. The tests are not part of CI; they are run manually.

## Running

All commands are PowerShell, run from the repository root.

1. Stop the dev stack if it is running (it uses the same host ports).
2. Start the scaled stack:
   ```powershell
   docker compose -f compose.yaml -f compose.scale.yaml -p kervan-scale up -d --build --scale app=3
   ```
3. Seed the database once (~45 s; 100k users, 20k products, 300k orders, 600k order items; the password of every seeded user is `password123`):
   ```powershell
   Get-Content load-tests/seed/seed-100k.sql | docker compose -p kervan-scale exec -T postgres psql -v ON_ERROR_STOP=1 -U kervan -d kervan
   ```
4. Browse + checkout:
   ```powershell
   docker run --rm -i --network kervan-scale_default -v "${PWD}\load-tests:/scripts" -e BASE_URL=http://nginx -e PEAK_RPS=2000 -e LABEL=3-replicas grafana/k6:1.8.3 run /scripts/browse-checkout.js
   ```
5. Stock contention:
   ```powershell
   docker run --rm -i --network kervan-scale_default -v "${PWD}\load-tests:/scripts" -e BASE_URL=http://nginx grafana/k6:1.8.3 run /scripts/stock-contention.js
   ```

k6 runs inside the stack's Docker network and talks to nginx directly. Going through `host.docker.internal` also works, but then the Docker Desktop port forwarding is part of what gets measured.

Summaries are written to `load-tests/results/` (git-ignored). Environment variables: `PEAK_RPS` (default 200), `CHECKOUT_VUS` (default 20), `LABEL`.

## Scenarios

- **browse**: `ramping-arrival-rate` from 10 to `PEAK_RPS` req/s over 2 min, then 1 min at `PEAK_RPS`. Mix: 50% product list (page 0-9, every third request filtered by category), 40% product detail (Redis-cached), 10% categories. Threshold p95 < 300 ms, no dropped iterations.
- **checkout**: 20 VUs for 3 min, each with its own seeded user: add to cart -> place order -> list orders, 1 s think time. Threshold p95 < 800 ms.
- **stock-contention**: 100 buyers race for a product with stock 25. A buyer can be turned away at the cart (stock already 0) or at checkout; both count as a correct rejection.
- **Global**: failed requests < 1%.

## Results

Measured on 2026-12-27 on Google Cloud (europe-west4-a, N2 VMs, Ubuntu 24.04), one role per VM:

| VM | Size | Runs |
|---|---|---|
| load | n2-standard-4 | k6 |
| proxy | n2-standard-2 | nginx |
| app x 3 | n2-standard-2 | one app replica each, limited to 1 CPU and 768 MB |
| data | n2-standard-4 | PostgreSQL, Redis, RabbitMQ |

The k6 scripts, the seed and the nginx settings are the ones in this repository; nginx got the replica addresses as a fixed list. The replicas were warmed up until JIT compilation used only a few percent of the CPU. The JVM heap was 50% of the container memory, as in the `Dockerfile`; see the memory note below.

Browse + checkout (browse ramps to the peak rate, checkout runs 20 VUs throughout). Failed requests were 0% in every run.

**3 replicas**

| | 1200 req/s | 1600 req/s | 2000 req/s (two runs) | 3000 req/s |
|---|---|---|---|---|
| browse p95 / p99 | 7 / 9 ms | 8 / 11 ms | 9 / 13 ms, 9 / 13 ms | 814 / 888 ms |
| checkout p95 / p99 | 10 / 14 ms | 11 / 18 ms | 13 / 22 ms, 14 / 27 ms | 832 / 925 ms |
| dropped iterations | 0 | 0 | 0, 0 | 35,446 (about 10%) |
| requests served (3 min) | 155,181 | 203,181 | 251,174, 251,173 | 333,575 |
| data VM CPU at peak | 34% | 44% | 54%, 55% | 69% |
| Redis cache hit ratio | 93% | 93% | 95%, 95% | 96% |

**1 replica**

| | 600 req/s | 900 req/s | 1200 req/s | 2000 req/s |
|---|---|---|---|---|
| browse p95 / p99 | 14 / 58 ms | 786 / 833 ms | 822 / 887 ms | 833 / 913 ms |
| checkout p95 / p99 | 31 / 112 ms | 782 / 837 ms | 833 / 921 ms | 857 / 1219 ms |
| dropped iterations | 0 | 3,674 (about 3%) | 28,892 (about 19%) | 110,626 (about 45%) |
| requests served (3 min) | 82,931 | 112,585 | 122,155 | 135,071 |
| data VM CPU at peak | 19% | 24% | 24% | 24% |
| Redis cache hit ratio | 87% | 89% | 91% | 91% |

The hit ratio is the Redis `keyspace_hits / (hits + misses)` delta over each run. It covers product details, the category list and the product list totals. The rows of a product list page are not cached and cost one SQL statement per request.

Stock contention (3 replicas, two runs): logins and cart clearing happen in `setup()`, so the 100 buyers start at the same moment. Both runs created exactly 25 orders, rejected the other 75 buyers with `409 INSUFFICIENT_STOCK` (at the cart or at checkout), ended with stock 0, and had 0 failed requests.

### Effect of caching the product list total

Every product list request used to count all matching products; without a category filter that reads the whole table. The same tests before that total was cached, on the same VMs:

| 3 replicas, 2000 req/s | count on every request | total cached for 1 minute |
|---|---|---|
| browse p95 (two runs) | 817 / 1113 ms | 9 / 9 ms |
| dropped iterations | 26,106 / 24,800 | 0 / 0 |
| data VM CPU at peak | 100% | 54% / 55% |

An index does not solve this, because the unfiltered count matches almost every row. One replica did not gain capacity, because there the app CPU is the limit, not the database.

## What this shows

- One replica serves 600 req/s and is saturated at 900. Its ceiling is about 860 req/s, set by its 1 CPU. Three replicas serve 2000 req/s with p95 9 ms and are saturated at 3000. The app is stateless (JWT, shared Redis cache, stock locking in PostgreSQL), so adding replicas adds capacity until the shared database becomes the limit.
- Correctness holds across replicas: stock is decremented with a conditional `UPDATE` in PostgreSQL, so no instance can oversell, even with 100 buyers hitting three replicas at once.
- Capacity estimate for 100k users: assume 100k daily users and 10% of them (10k) active in the busiest hour. At one request per active user every 30 s that is about 330 req/s; at one every 5 s it is about 2,000 req/s. In this setup one replica covers the lower estimate and three replicas cover the upper one.

## Caveats and known limits

- The load is synthetic, each run lasts 3 minutes, and most rates were run once. Treat the numbers as a comparison, not a guarantee.
- Memory: the Docker image gives the heap 50% of the container memory. Peaks were around 720 MB of the 768 MB limit, so there is little room left. With a 75% heap and no swap, the container ran out of memory and was killed during warm-up.
- Not measured here: the event consumer under load (that each order is confirmed once is covered by the integration tests, not by these runs).
- Each replica opens up to 20 database connections; replicas x 20 + headroom must stay below PostgreSQL `max_connections` (set to 200 in `compose.scale.yaml`). With many more replicas a connection pooler (PgBouncer) or read replicas would be needed.
- Product search (the `q` parameter) uses `LIKE` on `lower(name)` without a trigram index, so it scans the products table; a `pg_trgm` GIN index would be the fix. The load test does not exercise search for this reason.
- Seeded rows share 365 distinct `created_at` values, so "newest first" pages contain many ties.
- Order events are published after commit without an outbox; if RabbitMQ is down at that moment the event is lost (the order stays `PENDING`).
