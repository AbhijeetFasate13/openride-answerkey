# Guide 030 — Realtime Location

> **Status:** ready
> **Est. effort:** 25–30 hours
> **Prerequisites:** guide 020

---

## 1. Goal & the forcing problem

**Goal:** a WebSocket gateway ingesting driver location at firehose scale, keeping
*hot state* (latest position + availability) in Redis, serving `nearby` reads from
it, with backpressure and load shedding that degrade gracefully instead of dying.

**The forcing problem:** 10,000 drivers × 1 update/second is 10,000 msg/s arriving
continuously, forever, from connections that may vanish at any moment. Three ways
this kills naive implementations:

1. **One thread per connection** — 10k platform threads and their stacks exhaust
   memory long before you reach the target. (This is *the* motivation for the
   concurrency-model ADR below.)
2. **Unbounded queues** — producers outpace consumers; the queue grows until OOM.
   Latency doesn't degrade — it detonates.
3. **Stale data served as fresh** — a driver quit the app 20 minutes ago; without
   freshness tracking, riders see ghosts.

And the design tension you must resolve: location updates are **droppable by design**
(the newest one supersedes the last) but *availability flips* are not. Your drop
policy must distinguish them.

**Before you build, answer in writing:**
- What's the difference between backpressure (slowing producers) and load shedding
  (rejecting work)? Which applies to location, and why?
- Why is Redis the right store for latest-location but the wrong one for trip state?
- What does "ingest p99 < 100ms" mean end-to-end — frame arrival to readable-by-nearby?

## 2. Research topics

Start from [`references/05-websockets-realtime.md`](../references/05-websockets-realtime.md)
and [`references/01-java-jvm-concurrency.md`](../references/01-java-jvm-concurrency.md):

- Virtual threads vs event loop (Netty/Reactor) — *memory per connection, context-
  switching cost, which workloads favor which*
- WebSocket lifecycle — *handshake, ping/pong, close codes; detecting dead connections*
- Backpressure with bounded queues — *offer vs put vs drop policies*
- Redis GEO commands — *GEOADD/GEOSEARCH semantics and precision*
- Load shedding — *priority signals: what to drop first, what never to drop*
- Soak testing — *how do you detect a slow leak that needs 40 minutes to appear?*

## 3. Contracts (fixed)

### WebSocket endpoint

```
WS /ws/v1/driver/location        (driver authenticates later — guide 120; for now X-Driver-Id header)
Frame (JSON, one per message):
  {"d":"drv_123","lat":12.9716,"lng":77.5946,"ts":1755700000123}
  ts = device epoch ms; server rejects frames older than newest seen per driver
Server → driver: {"ack":<last accepted ts>} at most 1/second (coalesced)
```

### REST read path

```
GET /api/v1/drivers/nearby?lat=&lng=&radius_m≤5000&limit≤50
→ 200 [{driver_id, lat, lng, vehicle_type, last_seen_ms_ago}]  (available drivers only)
```

### State rules

- **Hot state (Redis):** latest position per driver (GEO set + hash), availability
  flag, `last_seen` — each with TTL 90s (freshness by expiry)
- **Durable state:** availability flips (ONLINE/OFFLINE) are written to Postgres
  (drivers.status from guide 010) — *never Redis-only*
- Location history: **out of scope** (guide 090 consumes it via events later)

### Throughput & degradation targets

| Metric | Target |
|---|---|
| Concurrent WS connections | 10,000 |
| Ingest rate sustained | 10,000 msg/s |
| Ingest p99 (frame → readable by nearby) | ≤ 100ms |
| Nearby read p99 | ≤ 20ms |
| 30-min soak at 50% load | heap flat, no connection leak |
| Overload behavior | bounded queues; location frames dropped oldest-first beyond queue limit; availability flips NEVER dropped; shed connections last |

### Metrics (exposed now, dashboards come in guide 100)

`location_frames_in_total`, `location_frames_dropped_total{reason}`,
`ws_connections_active`, `ingest_latency_seconds` (histogram),
`nearby_read_latency_seconds`, `redis_write_latency_seconds`

## 4. Build tasks

1. **Concurrency-model spike** (before anything): implement a 1k-connection echo
   server two ways — virtual threads, and Reactor Netty. Record memory per connection
   and message latency for both. This data feeds ADR-008; do not skip it.
2. WS gateway: accept, authenticate-lite (header), parse, validate (lat/lng bounds,
   monotonic ts per driver). *Check:* integration test — connect, send, ack.
3. Bounded ingest pipeline: parse → bounded queue → writer loop → Redis
   (GEOADD + hash + TTL refresh). Choose and document drop policy. *Check:* unit test
   — queue full ⇒ oldest location dropped, availability flip never dropped.
4. Availability flip path: ONLINE/OFFLINE control frames → Postgres write + Redis flag.
   *Check:* flip survives Redis flush.
5. `nearby` read: GEOSEARCH + fetch hashes + filter by availability + last_seen.
   *Check:* integration test with seeded geo data; stale drivers excluded.
6. Stale-driver sweeper: TTL expiry is the mechanism — prove it (write test), and
   add the `last_seen_ms_ago` field computation.
7. Load rig: script that opens N WS connections and pumps frames (k6 WS or custom).
   Calibrate to 10k conns / 10k msg/s on your hardware.
8. **Run the ladder:** 1k → 5k → 10k conns; record all six metrics at each rung.
9. **Soak:** 30 min at 5k conns/5k msg/s. Heap graph flat? File descriptors stable?
10. **Failure drills:** (a) kill Redis → nearby fails closed with 5xx + frames buffer
    bounded, recovery clean; (b) kill the writer loop thread/process → queue grows to
    bound, shedding engages, no OOM; (c) network-partition one client → dead
    connection detected within ping/pong interval.

**Out of scope:** matching (040), Kafka (060), authentication, multi-region, history
persistence.

## 5. Acceptance gates

- [ ] 10k conns / 10k msg/s sustained ≥ 10 min; ingest p99 ≤ 100ms; nearby p99 ≤ 20ms
- [ ] Metric tables published for each rung (1k/5k/10k)
- [ ] 30-min soak: heap flat (publish graph), zero fd leak
- [ ] **Drop-policy drill:** overload → location frames shed oldest-first, availability
      flips 100% delivered (counter-asserted)
- [ ] Redis-kill drill: fail-closed behavior + bounded buffering + clean recovery
- [ ] Stale driver excluded from nearby within 90s of going silent
- [ ] ADRs: *concurrency model (virtual threads vs event loop — with spike data)*,
      *drop policy & queue bounds*, *Redis TTL/freshness design*

## 6. AI guardrails

**Permitted:** "Review my bounded-queue consumer for lost-wakeup races" · "My heap
grows 2MB/min in soak — here's the JFR flame graph, what's retaining?" · "Interrogate
my ADR's event-loop vs virtual-threads reasoning."
**Banned:** "Build the WS gateway" · "Write the Redis pipeline."

## 7. Exit checklist

- [ ] All gates checked; rung tables + soak graph published
- [ ] ADRs filed — concurrency ADR must cite your own spike numbers
- [ ] Invariants: none new (T-1 arrives in guide 040) — confirm existing ones hold
- [ ] Journal: what surprised you about memory-per-connection
- [ ] Compared with `main`
