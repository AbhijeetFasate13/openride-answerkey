# ADR-009 — Drop policy & queue bounds for location ingest

Date: 2026-08-23 · Status: accepted · Run: guide 030 validation

## Context

Location updates are droppable BY DESIGN (newest supersedes oldest); availability
flips are state transitions that must never be lost. Producers (10k WS conns)
cannot be backpressured meaningfully — TCP buffers would hide unbounded growth
until OOM ("latency doesn't degrade, it detonates").

## Decision

1. ONE global bounded ingest queue (default capacity 100_000 ≈ 10 s of contract
   ingest) between WS parse and Redis writers.
2. When full: evict OLDEST frame to admit newest (`offerLast` + `pollFirst`
   eviction) — recency is the value; counted as
   `location_frames_dropped_total{reason="overflow"}`.
3. Availability flips bypass this queue ENTIRELY — they execute synchronously on
   the connection's virtual thread (Postgres write + Redis flag). They cannot be
   shed because they are never queued behind droppable work.
4. Writers are multiple virtual threads (4); safety under concurrency comes from
   the Lua monotonic-ts CAS, not from single-writer serialization.
5. Shedding order under overload: oldest location frames first → (if Redis down)
   whole batches dropped as `reason="redis_error"` → connections last (never
   killed for load in this stage).

## Rejected alternatives

- Per-connection queues: N×100k worst-case memory, OOM returns.
- Blocking put (backpressure): blocks the WS reader thread, head-of-line blocks
  ack/ping processing of OTHER frames on that connection; also pointless when
  newer frames will supersede the blocked one anyway.
- Dropping NEWEST on full (plain ArrayBlockingQueue offer): keeps stale data,
  discards fresh — inverted value.
- Unbounded flip lane growth: flips are rare (driver state changes), bounded in
  practice; monitored via counter if abuse becomes possible (auth stage).

## Consequences

- Under sustained overload the system degrades to freshest-effort positions with
  explicit drop counters — observable, bounded memory, no OOM.
- Drill asserts: queue full ⇒ oldest shed; flip delivery 100% under overload.
