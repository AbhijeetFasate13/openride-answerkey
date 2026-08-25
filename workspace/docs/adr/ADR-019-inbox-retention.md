# ADR-019 — Inbox retention & dedup storage fate

- **Status:** accepted · **Date:** 2026-08-24 · Deciders: validation run 8

## What failure forced this?

E-1 requires duplicate deliveries to collapse to one effect forever; deleting
inbox rows too early lets a redelivered old event reapply its effect (silent
divergence). The inbox row and its effect MUST share one transaction AND the
row must outlive any possible redelivery.

## Context

Kafka retention bounds redelivery: a partition cannot redeliver what it has
deleted (default logs kept ≫ our effect horizon). Offsets advance past a
record once committed; replay tooling can resurface old records though — so
retention must cover deliberate replays too (guide 060's replay is last-hour).

## Decision

- Inbox rows retained ≥ broker log retention (contract: no deletion this
  guide; revisit with analytics volume in guide 090).
- Dedup key: PK(event_id, consumer) — A-705 deviation from the contract's
  contradictory bare-PK + UNIQUE(event_id, consumer); multiple groups share
  the table.
- Effect + inbox insert share ONE db tx; offset commit strictly after (E-1).

## Tradeoffs accepted

Unbounded processed_events growth until 090 introduces aggregation/cleanup;
acceptable at current event volumes (~10⁴/day).
