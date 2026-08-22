# ADR 005 — Hikari pool sizing: 16

- **Status:** accepted
- **Date:** 2026-08-22

## What failure forced this?

The 500 RPS baseline initially breached latency thresholds. Diagnosis discipline
(F-010-06) proved pool size was *not* the cause — 5→16 moved nothing (142→626ms
variance was the missing list index) — but the experiment was required before that
conclusion was honest.

## Decision

`maximum-pool-size: 16`, `connection-timeout: 2000ms`.

## Math

- Postgres backend per connection ≈ one process; 16 × (few services) stays far below
  typical `max_connections=100` with headroom for ops sessions.
- Little's Law sanity: at 500 RPS × ~10ms DB time ≈ 5 concurrent DB-busy requests;
  16 gives 3× headroom before queueing begins.
- Pool ≫ threads is actively harmful (Postgres wiki): context-switch thrash.

## Alternatives considered

| Alternative | Why rejected |
|---|---|
| 5 (initial) | Fine at this load, no headroom for ladder rungs (110) |
| 50+ | Backend thrash; masks pool abuse instead of surfacing it |

## Consequences

- Future stages must re-derive, not inherit, this number per workload.
- If p99 spikes again, pool acquisition wait is now a *measured* non-cause at this
  scale — look elsewhere first.
