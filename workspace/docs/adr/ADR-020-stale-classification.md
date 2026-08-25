# ADR-020 — Stale-event classification policy (E-2)

- **Status:** accepted · **Date:** 2026-08-24 · Deciders: validation run 8

## What failure forced this?

At-least-once + concurrent producers mean lifecycle events arrive out of
order; applying `trip.cancelled` to an already-completed trip corrupts
downstream state. Consumers need an explicit policy, not ad-hoc ifs.

## Context

Envelopes carry uuid-v7 ids + occurred_at but no aggregate sequence number
(A-706): true per-aggregate ordering is approximated by the applied-event log
(notifications table holds every APPLIED lifecycle event per trip).

## Policy table

| Incoming event | Aggregate state (from applied log) | Classification |
|---|---|---|
| any lifecycle event | no terminal state applied | APPLIED |
| trip.cancelled / trip.expired | terminal already applied (completed/cancelled/expired) | IGNORED |
| lifecycle event older than terminal (occurred_at) | terminal applied | IGNORED |
| same-state duplicates | n/a | impossible — inbox dedup precedes classification |

Decisions recorded in event_classification(event_id, consumer, IGNORED,
detail); absence of row ⇒ APPLIED. Ignored events are still ACKed (they are
not errors).

## Tradeoffs accepted

Approximate ordering (wall-clock + application history) misclassifies only
when a terminal event was itself dropped before persisting — which E-3's
reconciliation makes visible instead of silent.
