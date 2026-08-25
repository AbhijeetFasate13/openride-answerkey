# ADR-018 — Polling relay vs Debezium CDC

- **Status:** accepted · **Date:** 2026-08-24 · Deciders: validation run 8

## What failure forced this?

Guide 070 requires publishing to survive process death between business commit
and broker ack. Ad-hoc "publish after commit" lost events permanently
(ADR-017's windows); only an atomic intent row + independent delivery path
closes them.

## Context

Scale today: tens of events/s, single Postgres, single broker. Team: one.
Latency budget: relay lag p99 < 2 s gate. Ops ceiling: no new infrastructure.

## Decision

In-JVM polling relay: `FOR UPDATE SKIP LOCKED` batch ≤200 inside one tx,
publish each, mark `published_at` after ack, commit. Poll interval 200 ms.

| | Polling relay (chosen) | Debezium CDC |
|---|---|---|
| p99 latency | ~0.2–0.5 s measured headroom vs 2 s gate | ~0.1–1 s (connector) |
| ops cost | zero new infra | Kafka Connect cluster + connector tuning + snapshot care |
| failure surface | relay tx contention only | Connect offsets, schema history topic |
| ordering control | explicit ORDER BY created_at | log order (= commit order) |
| when to revisit | lag p99 > 1 s sustained or >5 writer nodes | see triggers |

## Tradeoffs accepted

Polling adds ≤ poll-interval latency by construction; table growth managed by
cleanup job; WAL-level fidelity (Debezium) not needed yet.
