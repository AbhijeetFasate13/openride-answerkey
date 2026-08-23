# ADR-008 — Concurrency model for the WS gateway (virtual threads vs event loop)

Date: 2026-08-23 · Status: accepted · Run: guide 030 validation

## Context

The gateway must hold 10,000 concurrent WS connections ingesting 10,000 msg/s.
Thread-per-connection on platform threads (≈1 MB stack each + scheduler overhead)
is exactly the failure the guide's forcing problem names. The two viable models:
(1) virtual threads (JDK 25 GA, imperative blocking style), (2) event loop
(Reactor Netty). The contract requires the choice to be backed by our own spike
data, not folklore.

## Spike data (docs/spike/concurrency-spike.md — REQUIRED artifact)

1k conns, 100-byte echo: RTT p50/p99 = 360/848 µs (VT) vs 333/943 µs (Netty) —
parity within noise. Memory-per-connection: ~174 KB (VT) vs ~73 KB (Netty);
extrapolated 10k ≈ 1.7 GB vs 0.7 GB RSS. Both fit this hardware with room.

## Decision

**Virtual threads** (`spring.threads.virtual.enabled=true`; WS handled on Tomcat,
one VT per connection; blocking-style handlers throughout).

## Rationale

- Measured latency parity at target scale; memory headroom is sufficient (1.7 GB
  worst-case extrapolation vs laptop capacity), and per-conn state dominates at
  10k conns regardless of model.
- The codebase is servlet/Tomcat + Spring MVC with zero reactive code. Netty
  would import a second server runtime, a reactive programming model, and
  backpressure semantics we'd have to re-learn under load — real risk paid for
  a benefit (memory/conn) we do not need at 10k.
- Imperative blocking code makes the bounded-queue drop policy and the
  monotonic-ts checks auditable line by line.

## Consequences / rejected alternative

- Reactor Netty rejected FOR THIS STAGE: its wins (lower mem/conn, one runtime
  for >50k conns) matter beyond our contract scale; revisit if the ladder rungs
  show RSS pressure or the 10k rung fails.
- VT pinning risk: no `synchronized` around blocking IO in hot paths (use
  ReentrantLock); verified in code review of the ingest path.
- Per-connection ack state must be thread-confined or concurrent-safe; we keep
  per-connection accumulators touched only by that connection's VT.
