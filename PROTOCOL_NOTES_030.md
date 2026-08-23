# Validation Protocol Notes — Guide 030 (recorded BEFORE implementation)

Original: ORIGINAL_GUIDE_030.md · SHA256 6f7cb50a…65e294a (pinned)

## Claims to build

WS gateway ingesting driver location (JSON frame {d,lat,lng,ts}, monotonic ts
enforcement, acks coalesced ≤1/s), hot state in Redis (GEO set + hash + availability +
last_seen, TTL 90s), durable availability flips to Postgres, nearby REST read
(GEOSEARCH + availability filter + last_seen_ms_ago), bounded ingest pipeline with
drop policy (location droppable oldest-first, flips never), 10k conns / 10k msg/s,
ingest p99 ≤100ms, nearby p99 ≤20ms, 30-min soak flat heap/fds, failure drills
(Redis kill, writer kill, dead-client detection), six contracted metrics, ADR-008
concurrency model WITH spike data, plus drop-policy and TTL-freshness ADRs.

## Prerequisites assumed

Guide 020 complete. Dev stack (compose Postgres+Redis) healthy. k6 present (v2.2.0).

## Environment this run

Same machine (Apple Silicon laptop). JDK 25 (virtual threads GA). Spring Boot 3.5.4,
servlet/Tomcat stack from guides 000–020. compose project "compose".

## Objectively testable

1. Concurrency spike artifact: 1k-conn echo, BOTH models, memory-per-conn + latency
   numbers recorded (data artifact REQUIRED before ADR-008)
2. IT: connect → send frame → receive coalesced ack
3. Unit: queue full ⇒ oldest location frame dropped; flip never dropped
4. Flip survives Redis FLUSHALL (Postgres truth, rehydrated)
5. IT: seeded geo data → nearby returns available drivers only, stale excluded
6. TTL expiry = staleness mechanism proven by test; last_seen_ms_ago computed
7. Ladder rungs 1k/5k/10k conns & msg/s — all six metrics published per rung
8. Soak 30 min @ 50% — heap graph flat, fd count stable
9. Drills: Redis kill (fail-closed + bounded buffer + clean recovery); writer kill
   (shedding engages, no OOM); dead connection detected within ping/pong interval

## Ambiguities pre-registered (fix only when they bite)

- A-301: WS server tech unspecified (app is servlet/Tomcat today) → resolved BY the
  spike + ADR-008; both candidates implemented in spike before gateway build.
- A-302: ack coalescing mechanism unstated → per-connection latest-ts accumulator,
  flushed by scheduler at most every 1s when dirty.
- A-303: queue scope unstated (per-conn vs global) → ONE global bounded ingest queue;
  per-conn unbounded reads would reintroduce OOM at the socket layer otherwise.
  Size documented in ADR-009.
- A-304: key layout unstated → geo:`drivers` (GEO), driver:{id}:pos hash
  (lat,lng,ts,type), driver:{id}:meta (avail,last_seen). TTL refreshed on every write.
- A-305: nearby's vehicle_type source unstated → copied into pos hash at ONLINE flip
  from Postgres drivers row (Redis must not be joined back to PG per read).
- A-306: control-frame shape for availability flip unstated → {"d":…,"status":
  "ONLINE"|"OFFLINE","ts":…} distinguished from location frames by absence of lat/lng.
- A-307: monotonic-ts enforcement atomicity → Lua CAS (reject if incoming ts ≤ stored),
  so concurrent writer loops can't regress freshness.
- A-308: 10k-conn load generator: k6 WS scenarios cap out well below target on a
  laptop → custom Java load rig permitted by contract ("k6 WS or custom").
- A-309: metric names map to Micrometer counters/histograms verbatim.
- A-310: "ingest p99 end-to-end" measurement point → ts stamped at frame-parse entry,
  compared at first Redis-write success readable by GEOSEARCH (same pipeline).

## Forcing-problem answers (in writing, §1)

- Backpressure slows producers to consumer speed (TCP window fills, frames queue in
  kernel) — right for location, which we'd drop anyway. Load shedding rejects work
  already accepted — required once buffers are full because WS producers won't slow
  down voluntarily; location is droppable so shed oldest-first; flips are not
  droppable so they bypass the shed path entirely.
- Redis fits latest-location because loss is self-healing (next update arrives in 1s)
  and TTL IS the freshness semantics. Trip state is money/legal adjacent: losing it
  on flush/failover is unrecoverable, no next-update exists, and audit requires
  durability — hence Postgres.
- Ingest p99 <100ms means: device frame hits the socket → parsed+validated → through
  bounded queue → Redis GEOADD committed AND visible to GEOSEARCH — measured wall-
  clock from server-side parse-entry timestamp to read visibility, not just queue hop.

## Success criteria

All 9 objective claims executed with evidence; failures logged before fixes;
spike data artifact precedes ADR-008; ladder tables + soak graph published;
clean-room pass; ANNOTATED_GUIDE_030.md + report Run-4 + session log appended.
