# ADR-015 — Topic topology & partition counts

- **Status:** accepted
- **Date:** 2026-08-24
- **Deciders:** validation run 7 (guide 060)

## What failure forced this?

Ordering and parallelism pull in opposite directions: too few partitions cap
consumer throughput (one partition = one consumer thread in a group), too many
fragment ordering domains and multiply rebalance/replication overhead. Without
a written number, the first lag incident would trigger an ad-hoc repartition
— which Kafka cannot do for an existing topic without re-keying.

## Context

Contract fixes both topics at **6 partitions**, keyed by trip_id / driver_id.
Measured floor from the ordering gate (single producer, acks=all, sync send):
~1.5k events/s per producer; consumer side inserts one PG row per notification
event (~2k rows/s single consumer on this laptop). Target headroom stated by
the curriculum ladder: guide-110 load runs at 5k rps with every request
emitting ≤1 trip event → worst sustained ≈5k events/s.

Throughput math:
- write path: 6 partitions × ~1.5k/s measured single-producer ≈ 9k/s aggregate
  producer ceiling ≥ 5k target ✓
- read path: 6 partitions allow up to 6 group members; at 2k rows/s per
  member ≈ 12k/s ceiling ≥ 5k ✓ with 3 members at 66% headroom
- skew: keying by trip_id means hot trips serialize, but a trip emits O(10)
  events over minutes — no realistic hot key saturates a partition

## Decision

`trip.events` and `driver.events`, 6 partitions each, replication factor 1 in
dev (RF≥3 deferred to the platform guide), keys as contracted. Producer picks
partition via default murmur2(key) hashing — sticky partitioners disabled by
explicit keying everywhere.

## Alternatives considered

| Alternative | Why rejected | What would change our mind |
|---|---|---|
| 3 partitions | read ceiling 6k/s leaves no member-failure headroom | if broker count stays 1 forever |
| 12 partitions | doubles open file handles/fetchers for zero current need | if consumer-side insert cost drops 4× or event volume >10k/s |
| random/none keying | destroys per-trip ordering (ordering gate fails) | never |

## Tradeoffs accepted

Per-key serialization is absolute: a single trip's events can never be
processed in parallel. Partition-count changes post-launch require a new
topic + dual-write migration.
