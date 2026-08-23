# ADR 007 — Rate limiting: token bucket in Lua, shared across replicas, fail-open

- **Status:** accepted
- **Date:** 2026-08-23

## Context

Guide 020's contract: per-API-key limits (capacity 50, refill 25/s) enforced
with `X-RateLimit-Limit / Remaining / Reset` headers and `429 + Retry-After`,
and the budget must be **shared across replicas** (the drill proves it: two
JVMs must jointly honor one bucket, not two).

## Decision

1. **Algorithm: token bucket** with millisecond-refill math, state kept in a
   Redis hash (`ratelimit:<clientId>` → `tokens`, `ts`).
   Chosen over fixed/sliding window because the contract's `Reset` header is
   naturally "seconds until one token", and bursts below capacity must pass —
   both are awkward to express in window counters (F-020-04: a naive
   sequential-burst test passes under windows but not under real budgets).
2. **Atomicity: single Lua script.** Read-refill-decide-write in one
   round-trip; no GET-then-SET race between replicas. The script returns
   `{allowed, tokens, reset}` as strings (F-020-04: mixed-type Lua replies are
   rejected by Lettuce's default codec — all-string returns are the portable form).
3. **Key TTL**: `max(2 × capacity/refill, 60 s)`. Idle keys self-clean; a
   bucket can never be silently dropped mid-burst.
4. **Fail-open on Redis errors**: if Redis is down, requests pass. A cache
   outage must degrade to "no limiting", not "no service" — the API's own
   dependencies (PostgreSQL) remain authoritative for correctness.
5. **Enforcement point: servlet Filter** (not interceptor/annotation) so the
   decision precedes all controller work; `/healthz`, `/readyz`, `/dev/**`,
   `/actuator` are exempt (probes must never be rate-limited into false alarms).
6. **Client identity: `X-Api-Key` header**, falling back to remote IP. The
   header is the guide's contract; IP fallback keeps unauthenticated abuse
   bounded without inventing an auth scheme the guide does not specify.

## Evidence

- RateLimitIT: burst of capacity+1 → exactly one 429; headers present and sane.
- `verify-guide020.sh` two-replica drill: 160 concurrent requests across two
  JVMs → 56 allowed / 104 rejected, rejections split 54/50 — one shared bucket.

## Consequences / risks

- Lua state is per-key with no global accounting; a client rotating API keys
  multiplies their budget. Acceptable: the guide's threat model is accidental
  overload, not adversarial key rotation.
- Fail-open means a Redis outage removes the safety net silently; mitigated by
  `cache.error`-style alerting hooks if/when ops tooling lands (guide 030+).
