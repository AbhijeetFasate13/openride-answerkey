# PROTOCOL_NOTES — Guide 060 (Event Backbone / Kafka)

Recorded BEFORE implementation, per protocol phase 2. ORIGINAL pinned:
`4606da8f562d5bf47ba3e142c42048d48d99e2b378df912a1d96d47ea18a2365`.

## Pre-registered ambiguities

- **A-601** Envelope demands `event_id` = "uuid-v7 (time-ordered)". Neither
  JDK 21 nor JDK 25 ships a public UUIDv7 API. Choice needed: hand-roll v7
  (48-bit ms timestamp + random) or add a lib. Shared-envelope test must decide
  HOW STRICTLY to check v7-ness (version nibble == 7? monotonic order?) without
  over-constraining.
- **A-602** `trace_id: "<otel trace id>"` — the app has NO OpenTelemetry
  instrumentation (guide 100 introduces observability). Where does trace_id come
  from today? Options: MDC lookup if present, else random 32-hex placeholder.
  Must document as accepted-for-now.
- **A-603** "Guide 050's intents now execute as: publish to trip.events." The
  existing intent kind is literally `NOTIFICATION` with a printed effect and one
  call site (`complete`). Which transitions publish which of the 6 contracted
  events (requested/driver_assigned/started/completed/cancelled/expired)? And
  does `trip.requested` fire on trip CREATION (matching flow) rather than a
  transition? Map each FSM edge → event explicitly in code + tests.
- **A-604** Existing `NOTIFICATION` intent effect (stdout print): replaced by
  the new notification-module consumer path, or kept alongside? The guide says
  the notification module persists `notifications` rows for
  `driver_assigned`/`trip_started`; the legacy intent print seems superseded.
  Decision must be explicit (and g050 drills may depend on the old behavior).
- **A-605** Replay semantics unspecified beyond `make replay TOPIC=..FROM=<ts>`:
  re-drive by REPUBLISHING to a replay topic consumed by the same group, or by
  seeking group offsets back and filtering by occurred_at? Consumers' event_id
  dedup makes either safe; pick one, justify in ADR/drill output.
- **A-606** Lag metric per topic/partition at `/metrics`: needs admin
  end-offsets minus committed offsets FOR WHICH GROUP(S)? Presumably our
  notification group only. Gauge refresh cadence (poll vs on-demand) is open.
- **A-607** Compose + Testcontainers broker images: confluentinc/cp-kafka vs
  apache/kafka (native, KRaft-only). Testcontainers now has
  `org.testcontainers.kafka.KafkaContainer`. Pin versions; single-broker KRaft.
- **A-608** Ordering gate says "across producer restarts": test must CLOSE the
  producer mid-stream and reopen; note that idempotent producer guarantees
  per-partition order only within one producer session unless
  `enable.idempotence=true` (default with acks=all in modern clients) AND
  `max.in.flight<=5` — verify client defaults preserve order under retry.
- **A-609** Rebalance drill "kill consumer mid-stream under load": load level
  undefined. Follow prior-guide drill style: scripted harness (drills-g060.sh)
  against a real broker, publishing steady traffic while a consumer JVM is
  SIGKILLed; measure stabilize time, duplicates handled, zero loss.
- **A-610** `driver.events` topic contracted with 3 initial event types
  (online/offline/offer_declined) but the Wiring requirements section mandates
  ONLY trip-transition publishes. Is producing driver events in scope this
  guide, or is topic creation alone sufficient? Default: create topic + envelope
  support; produce online/offline if endpoints exist; defer offer_declined
  unless matching offers already have a decline seam.
- **A-611** Partition-count ADR requires "throughput math": derive from measured
  producer/consumer throughput (ordering test gives a floor) against a stated
  target; 6 partitions is fixed by contract — math defends it as ≥ requirement,
  not chosen freely.
- **A-612** Duplicate-delivery gates: distinguish DUPLICATE PUBLISH (producer
  retries after timeout → two copies on topic) from DUPLICATE DELIVERY
  (redelivery after rebalance/no-commit). Both must collapse to one
  notifications row via PK(event_id); test BOTH paths explicitly.
- **A-613** Known dual-write gap (ADR required): DB commit succeeds, Kafka
  publish fails → event lost forever until 070 outbox. The intent mechanism
  mitigates (pending_intents durable, recovery re-drives) — clarify whether
  intent-based publishing already closes most of the gap or merely narrows it
  (publish itself can still fail post-recovery; no retry/backoff on publish).
  ADR must name the exact failure window.
- **A-614** Notifications table schema not specified: minimal columns
  (event_id PK, trip_id, type, created_at) suffice; V5 migration.

## Environment pre-checks (standing facts applied)

- Native redis-server owns :6379; app/tests target it directly (F-030-03 rule).
  Compose Postgres :5432 was `make down`-ed last session, volume RETAINED —
  `make up` restores seeded dev DB (V1–V4).
- COMPOSE_PROJECT_NAME pinned `-p compose` in Makefile; never rely on ambient env.
- Pin 127.0.0.1 everywhere (F-050-02); non-retrying clients for any
  rate-limit-sensitive harness; pidfiles + lsof port checks in drill scripts
  (F-050-05); NEVER pkill -f self-matching patterns (F-040-15).
