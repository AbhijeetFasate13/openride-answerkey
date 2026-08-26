# ADR-027 — Per-dependency circuit breaker

Reproduced failure: flaky profile at sustained failure rates kept burning full
timeouts per call (m85c baseline) — callers waited seconds for guaranteed loss.

Pattern: sliding outcome window; OPEN at ≥50% failures over ≥20 calls;
HALF_OPEN admits exactly one probe after 30 s open (single-flight permit,
concurrency-tested); success re-CLOSEs and resets the window, failure re-OPENs
with a fresh timer. State + transitions exported as Micrometer gauges/counters.
Breaker observes every underlying attempt (retry attempts included); breaker-open
itself is NOT recorded as a dependency outcome and is not retried in-process.

New failure accepted: transient bursts can trip it (false positives); the
probe mechanism self-heals within one open-ms window (measured: fail-fast call
61 ms end-to-end vs 3 s budget).
