# ADR-016 — Producer reliability settings (acks=all, idempotence)

- **Status:** accepted
- **Date:** 2026-08-24
- **Deciders:** validation run 7 (guide 060)

## What failure forced this?

With `acks=1`, a leader crash after local append but before ISR replication
silently loses the last events — for trip lifecycle events that means a
notification never exists anywhere. Without idempotence, a broker-side retry
after an ack timeout DUPLICATES an event the producer already sent (duplicate
notifications, double-counted analytics). Both failures are invisible at dev
scale and appear exactly when brokers first get restarted in anger.

## Context

Guide contract: "Producer config: acks=all, idempotent producer ON — justify
both." Events are keyed; ordering gate demands per-key order ACROSS producer
restarts. spring-kafka producer properties:
`acks=all`, `enable.idempotence=true` (implies `max.in.flight≤5` with ordering
preserved under retries), delivery waits bounded by our publish wrapper's
5 s timeout so intent execution cannot hang forever.

Measured: ordering gate passed with 4 mid-stream producer restarts ×200
events — strict per-partition sequence observed, zero loss/dupes.

## Decision

Every production send goes through `EventPublisher`: validate envelope →
sync send (`get(5s)`) on acks=all + idempotent producer. Failures propagate
to the caller (intent executor logs WARN and drops — see ADR-017).

## Alternatives considered

| Alternative | Why rejected | What would change our mind |
|---|---|---|
| acks=1 | leader-crash loss window | fire-and-forget telemetry topics only |
| acks=all w/o idempotence | broker retries duplicate events | none — duplicates break E-1 economics |
| async fire-and-forget | no backpressure; silent loss | if publish latency p99 ever gates requests |

## Tradeoffs accepted

Sync sends put broker RTT inside intent-execution time (~1–3 ms here).
Throughput ceiling per producer lower than pipelined async batches — fine at
current volumes; revisit with the guide-110 ladder numbers.
