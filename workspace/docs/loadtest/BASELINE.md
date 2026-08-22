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
