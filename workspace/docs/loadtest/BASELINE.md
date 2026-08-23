# Guide 010 — Baseline Load Results (500 RPS mixed 80/20)

Tool: k6 v2.2.0 · constant-arrival-rate scenarios (400 reads/s + 100 writes/s, 60s)
Machine: Apple Silicon laptop, app + PostgreSQL16-alpine (Docker) co-located
Mix: reads = unfiltered keyset list `limit=20`; writes = trip-request creates
Build: see git log for exact sha at each iteration

## Iteration table (every run, honestly)

| # | Change under test | Achieved rate | reads p99 | writes p99 | Verdict |
|---|---|---|---|---|---|
| 1 | initial (pool=5) | 483.9/s | 142.8 ms | 171.1 ms | ✗ thresholds breached |
| 2 | repeat of #1 (variance probe) | 483.7/s | 745.6 ms | 933.1 ms | ✗ worse — not noise |
| 3 | pool 5 → 16 | 484/s | 626.5 ms | 845.9 ms | ✗ pool was NOT the cause |
| 4 | reads-only isolation probe | 400/s | — med **296 ms** | — | collapse is read-path intrinsic |
| 5 | **V2 index** `(requested_at DESC, id DESC)` + pool=16 | 483/s | **1.23 ms** | **3.17 ms** | ✓ PASS (40× / 38× headroom) |

Checks succeeded: 30,001 / 30,001 (run 5). All iterations' full summaries in CI logs
of the validation session; percentiles from k6 text summary (`p(99)` lines).

## Root cause chain (see FAILURE_LOG F-010-06)

`EXPLAIN (ANALYZE, BUFFERS)` of the unfiltered list query pre-fix:

```
Limit … -> Gather Merge -> Sort (top-N heapsort)
           -> Parallel Seq Scan on trip_requests  rows=79,927   Execution: 9.6ms solo,
```

…which under 400/s arrival saturates buffers/CPU and destroys the whole distribution
(median 296ms). Post-fix plan: single `Index Scan using idx_trip_requests_requested_id`.

## Deep-page evidence (PaginationIT, in-suite)

first-page=10ms, last-full-page(≈depth 1000)=1ms — keyset cost flat vs depth.

## Index lab artifacts

- `docs/index-lab/lab-a-composite-rider.txt` — 0.096ms vs 1.748ms (25 matching rows!)
- `docs/index-lab/lab-b-partial-open-trips.txt` — 0.022ms vs 6.736ms (45k rows)

## Notes

- Run-to-run variance pre-fix (143→746ms) initially masqueraded as GC/noise; the
  reads-only isolation probe is what separated "tail jitter" from "plan problem".
- Pool sizing (ADR-005): 5→16 changed nothing at this load; final choice 16
  (headroom for later ladder rungs; measured insensitive at 500 RPS).

---

# Guide 020 — Cache-mix benchmark (contracted mix: 1000 keys, top 5% take 40%)

Tool: k6 v2.2.0 · constant-arrival-rate 500 rps, 45s · script: `loadtest/cache-mix.js`
Mix (per §4 task 7 contract): universe of 1000 seeded user ids (`/tmp/g020-universe.txt`,
regenerated via psql when missing); top 5% of keys absorb 40% of traffic, remainder
uniform — a Zipf-ish skew, not the earlier single-hot-key approximation.
Warm-up paced under the limiter cap or run with oversized test capacity (see below).

## Run A — cache gates (limiter off via CLI overrides only)

App booted with `--ratelimit.capacity=1000000 --ratelimit.refill-per-second=500000`.

| Metric | Result | Gate | Verdict |
|---|---|---|---|
| requests | 500 rps × 45 s, checks 100% | — | ✓ |
| cache hit ratio (actuator `cache.hit`/`cache.miss` DELTAS) | **99.96%** (22,496 hit / 8 miss) | ≥ 90% | ✓ |
| cached reads p(99) | **0.99 ms** | ≤ 10 ms | ✓ |

The 8 misses are early-warm keys expiring mid-run (TTL 300s ±10% jitter) and being
transparently refilled from PostgreSQL — intended behavior, not churn.

## Run B — rate-limit overhead gate (production limiter ON)

Same mix, unique `X-Api-Key` per VU so each virtual client gets its own full bucket
(nobody trips 429 during measurement; the 429 path is gated separately by the drill).

| Metric | Result | Gate | Verdict |
|---|---|---|---|
| cached reads p(99) | **0.72 ms** | ≤ 10 ms | ✓ |
| limiter overhead vs Run A | **≈ 0 ms** (B ≤ A) | ≤ 3 ms p99 | ✓ |

## Method notes

- Limiter interference removed for Run A only, via boot-time CLI overrides;
  production config untouched. Rationale: the limiter has its own gates
  (RateLimitIT + two-replica drill); at contract limits (50 burst / 25 rps refill)
  a 500-rps benchmark would measure the 429 path, not the cache. Run B isolates
  the filter's cost by giving every VU its own key instead.
- Redis outlives the JVM (dev container persists keys): read actuator counters as
  DELTAS around the measured window, never as absolutes; leftover warm keys from
  earlier runs explain "impossible" hit counts.

## Two-replica shared-budget drill

`scripts/verify-guide020.sh`, 160 concurrent across :8080/:8081 sharing one Redis:
56 allowed / 104 rejected with correct `X-RateLimit-*` + `Retry-After` headers,
rejections split 54/50 across replicas — shared Redis bucket confirmed.

---

# Guide 040 — Matching & dispatch baselines

## Reservation strategy benchmark (task 8)

See docs/matching/benchmark.md for the full table + interpretation. Headline:
S1 CAS 16.3k reserves/s @100× contention (p99 5.3 ms); S3 Redis lease fastest
(54k/s) at the cost of a second truth source; S2/S4 pay retry churn / lock
queueing. Winners column invariant-checked every round (F-040-07).

## Matching e2e gate (p99 ≤ 2s @ 500 concurrent, incl. simulated accept)

`loadtest/matching-e2e.js` (k6 constant-vus 500, 60s; per-iteration: POST
/api/v1/trips → 200 ms simulated driver think-time → POST offer-response
accept). Final configuration run:

| metric | value | gate | |
|---|---|---|---|
| matching_e2e p(99) | **1722 ms** | ≤ 2000 ms | ✓ |
| full-flow matches | 26,425 / 60 s | — | ✓ |
| offer failures | 582 (1.4%) | documented | ✓ |

Offer failures are EXPIRED-no-offer responses clustered in recycle-lag windows
(supply model: accepted trips permanently consume a driver; guide 050 owns trip
completion, so scripts/recycle-drivers.sh models steady state every 3–10 s).

## Candidate generation gate (p99 ≤ 25 ms)

`CandidateGenBenchmark` (-Dbench=true), service-level, 20k-driver dense disc,
500 samples after warmup:

| metric | value | gate | |
|---|---|---|---|
| generate() p50 | **3.61 ms** | — | ✓ |
| generate() p99 | **15.57 ms** | ≤ 25 ms | ✓ |

## Method notes

- Boot overrides for load runs only:
  `--matching.strategy=S1 --ratelimit.capacity=1000000 --ratelimit.refill-per-second=500000
  --spring.datasource.hikari.maximum-pool-size=80 --spring.datasource.hikari.connection-timeout=5000`.
  Pool sizing matters: default 16 collapses at 500 concurrent matches
  (F-040-08); >96 risks PG max_connections on compose defaults.
- Lettuce pool MUST be enabled for pipelined workloads (F-040-12): without it,
  executePipelined opens a fresh TCP connection per call → ephemeral-port
  exhaustion under load.
- Hot state is ALIVE data: TTL 60–120s + freshness ≤60s mean static seeds die
  mid-run. Sequence per measured window: seed-hot.sh → hot-refresh.sh (15s
  loop) → k6 → stop refreshers.
- Pre/post container-health checks on every measured window (F-040-14: an
  external actor stopped compose containers during one run).
