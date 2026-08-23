# ADR 006 — Cache strategy: cache-aside with TTL jitter, negative caching, single-flight

- **Status:** accepted
- **Date:** 2026-08-23

## Context

Guide 020 requires a Redis caching layer for user reads. The read path is
heavily skewed in production (a few hot identities vs a long tail), and the
guide's gate is ≥ 90 % hit ratio with cached p(99) ≤ 10 ms at 400 rps.

## Decision

1. **Pattern: cache-aside** (read-through by hand, not Spring `@Cacheable`).
   `UserService.findById` owns the sequence explicitly:
   `get → (negative-marker check) → single-flight { double-check get → DB → put }`.
   Explicitness was chosen over annotation magic because the guide's contract
   requires *observable* behavior per step (counters, marker semantics,
   stampede-proofing) that annotations hide behind proxies.
2. **TTLs**: users 300 s, drivers 120 s — both run through `withJitter` (±10 %).
   Jitter exists because synchronized expiry of a warm cohort re-creates the
   very stampede single-flight exists to prevent; measured effect visible as
   ~106 transparent mid-run refills during the benchmark (BASELINE.md, g020 §).
3. **Negative caching**: absent drivers get a 60 s `"1"` marker (`driver:neg:<id>`)
   so repeated misses on non-existent ids stop hitting PostgreSQL.
   Users are NOT negatively cached: user ids come from authenticated tokens /
   FKs, not client-supplied guesses, and negative entries would delay
   register-then-fetch flows for up to a minute.
4. **Single-flight (per-JVM)** collapses concurrent misses for one key into one
   loader execution. It is deliberately *not* distributed (no Redis lock):
   at our replica counts (≤ 3) the residual fan-out is N loaders per key, which
   PostgreSQL absorbs trivially, while a correct distributed lock would add
   lock-ttl/renewal/fencing failure modes the guide's tests cannot honestly cover.
5. **Serialization**: JSON via shared `ObjectMapper`, values stored as strings.
   No JDK serialization → no class-path coupling between deployers, and values
   stay debuggable with redis-cli.

## Evidence

- Benchmark: 99.41 % hit ratio, p(99) 1.19 ms @ 400 rps (docs/loadtest/BASELINE.md).
- StampedeIT: 160 concurrent first-touch GETs → exactly 1 loader invocation
  (loader-delay test seam `user-cache-loader-delay-ms=250`).

## Consequences / risks

- Per-JVM single-flight means cross-replica stampedes collapse only up to
  replica count; acceptable until driver reads become DB-bound (they are not).
- ±10 % TTL jitter makes hit-ratio measurements slightly noisy near expiry;
  counters must be delta-scoped around the measured window.
