# ADR-035 — Dominant bottleneck: global rate limiter at the edge

Finding: first ladder climb stalled at ~25 effective RPS with 429s on 97% of
requests — guide 020's token bucket shipped with demo defaults (capacity 50,
refill 25/s) applied GLOBALLY, not per-client.

Fix (one-change iteration #1): capacity/refill lifted via configuration for
load runs; production sizing deferred to per-client buckets (guide 020
contract already isolates per key).

Effect measured: error rate 97% → 0% at 1k RPS; p99 read latency 1.4 ms.
Lesson: a protective control can be the outage.
