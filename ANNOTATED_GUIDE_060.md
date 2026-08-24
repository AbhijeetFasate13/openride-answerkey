# ANNOTATED_GUIDE_060 — Event Backbone (Kafka)

> Validation annotations for `ORIGINAL_GUIDE_060.md` (sha256 4606da8f…).
> Updated INCREMENTALLY as roadblocks hit during implementation — never
> retrofitted. Format mirrors ANNOTATED_GUIDE_010–050. ⚠️ entries reference
> FAILURE_LOG ids (F-060-xx) and pre-registered ambiguities (A-6xx,
> PROTOCOL_NOTES_060.md).

## §1 Goal & forcing problem

*(no roadblocks)*

## §2 Research topics

*(no roadblocks)*

## §3 Contracts

- ⚠️ **A-601** — "uuid-v7" has no JDK API; hand-roll the generator and decide
  how strictly to validate (version nibble 7 + RFC variant is enough).
- ⚠️ **A-602** — `trace_id` has no upstream tracer until guide 100; MDC lookup
  with random-32-hex fallback, documented as accepted-for-now.
- ⚠️ **A-603** — "intents execute as publish" needs an explicit edge→event map:
  only DRIVER_ASSIGNED / TRIP_STARTED / TRIP_COMPLETED / CANCELLED_* / EXPIRED
  have contracted events; arriving/at-pickup publish nothing;
  trip.requested fires at CREATION (matching flow), not a transition row.

## §4 Build tasks

### Task 1 (compose + Testcontainers smoke)
- ⚠️ **F-060-03** — TC's new `org.testcontainers.kafka.KafkaContainer` cannot
  boot `apache/kafka`: it sets LISTENERS to 0.0.0.0 without advertised
  listeners → broker aborts ("nonroutable meta-address"). Compose keeps
  apache/kafka with explicit ADVERTISED_LISTENERS=127.0.0.1:9092; Testcontainers
  side switched to `ConfluentKafkaContainer`.
- <details><summary>Hint 1</summary>The container dies BEFORE Kafka logic —
  compare the entrypoint's config validation error with the env vars your test
  framework injects.</details>
- <details><summary>Hint 2</summary>advertised.listeners must be a routable
  address; a listener bind address of 0.0.0.0 falls through to advertised when
  nothing overrides it.</details>
- <details><summary>Hint 3</summary>Use ConfluentKafkaContainer for ITs (it
  derives advertised from the mapped port); keep apache/kafka in compose where
  you set KAFKA_ADVERTISED_LISTENERS yourself. Last resort: answer key
  workspace/app/src/test/java/com/openride/common/events/KafkaIntegrationTest.java</details>

### Task 2 (envelope + producer wrapper)
- ⚠️ **F-060-01** — first build: spring-kafka blocking send returns
  SendResult (metadata via getRecordMetadata()); Boot's container-factory
  configurer generics bite; Spring KafkaAdmin ≠ AdminClient; Gauge builder
  doesn't return its backing AtomicLong. Five small API-shape errors, one batch.
- <details><summary>Hint 1</summary>If the very first compile fails, check you
  are using spring-kafka's types as spring-kafka defines them, not kafka-clients
  look-alikes.</details>
- <details><summary>Hint 2</summary>KafkaTemplate.send(...).get() →
  SendResult → .getRecordMetadata(); Micrometer Gauge.builder(...).register()
  returns a Gauge — keep the AtomicLong yourself.</details>
- <details><summary>Hint 3</summary>Last resort: answer key
  workspace/app/src/main/java/com/openride/common/events/EventPublisher.java</details>

### Task 3 (transitions → events via intents)
- ⚠️ **F-060-04** — `@ConditionalOnBean(KafkaTemplate.class)` on component-
  scanned beans is ALWAYS false: user beans register before auto-configuration,
  so the condition can't see KafkaTemplate. Publisher/consumer/lag beans were
  silently absent. Fix: drop the conditions; degrade gracefully when no broker.
- <details><summary>Hint 1</summary>Symptom: intent logs say the publisher was
  dropped even though Kafka is reachable and the bean class exists.</details>
- <details><summary>Hint 2</summary>@ConditionalOnBean is documented to work
  reliably ONLY inside auto-configuration classes — ordering of bean
  registration decides what it can see.</details>
- <details><summary>Hint 3</summary>Delete the conditions (spring-kafka's
  auto-config always provides KafkaTemplate) and make publish best-effort.
  Last resort: answer key workspace/app/src/main/java/com/openride/common/
events/EventPublisher.java</details>
- ⚠️ **F-060-02** — publish intents inherit V4's pending_intents FK on trips:
  any IT deleting trips directly must delete pending_intents (+ notifications)
  FIRST (F-050-07 ripple family).
- ⚠️ **F-060-05** — e2e walk must respect the FULL legal chain (assign →
  arriving → at-pickup → start → complete); skipping steps earns 409s from the
  FSM you just validated (F-050-03 family).
- ⚠️ **A-604** — legacy g050 NOTIFICATION intent (stdout) kept untouched so
  g050 drills stay meaningful; PUBLISH_TRIP_EVENT is a new kind alongside it.

### Task 4 (notification consumer)
- *(roadblocks covered by F-060-04; dedup = PK(event_id) + ON CONFLICT DO
  NOTHING, manual ack AFTER handling)*

### Task 6 (ordering proof)
- *(passed first run: same-key order holds across producer restarts because
  idempotent producer preserves per-partition order; cross-key inversion
  observed across ≥2 partitions)*

## §5 Acceptance gates

All measured PASS (run 7, 2026-08-24):

- ✅ **Per-key ordering across producer restarts** — `OrderingProofIT
  .sameKeyOrderSurvivesProducerRestarts`: 1000 events, producer closed/reopened
  every 200 sends, consumed sequence exactly 0..999, single partition.
- ✅ **Cross-key reordering observed + explained** — same class: 1000 distinct
  keys over ≥2 partitions; strict inversion found in merged stream (reason:
  keys hash independently to partitions; each partition only orders ITSELF).
- ✅ **Duplicate-delivery drill → zero duplicate effects** — DuplicateDeliveryIT:
  literal double publish → exactly 1 notifications row (PK event_id).
- ✅ **Rebalance drill timeline** — drills-g060.sh (1): kill -9 consumer A
  mid-stream @2k events in flight → group re-assigned to B → drained to zero
  lag → 6000/6000 rows (zero loss). Timeline: kill at ~+4s, zero lag ≈ +90s.
- ✅ **Lag visible in /metrics under load** — drill (2): 30k burst with listener
  frozen (`spring.kafka.listener.auto-startup=false`) → gauge
  `kafka.consumer.lag{topic,partition,group}` read max=27506 from
  /actuator/metrics; tag breakdown queryable.
- ✅ **Replay tool works + proves safety** — `make replay TOPIC=trip.events
  FROM=<-1h>` republished 35209 events; notifications count unchanged (62000).
- ⚠️ **F-060-08b** (design gap the drills forced): consumer error taxonomy —
  unparseable records are ack+counted (`kafka.notifications.malformed`),
  NOT retried; only transient failures stay unacked. Without this one bad
  record blocks its partition forever. Dead-letter routing remains out of scope.

## §7 Exit checklist

- ADRs filed: ADR-015 (topology/partition math), ADR-016 (producer
  reliability), ADR-017 (dual-write gap w/ exact failure windows).
- Journal: docs/spike/rebalancing-journal-g060.md.

### Task 7/8 + §5 gates (drills)
- ⚠️ **F-060-08/08b** — drill emitters produced malformed event_ids (and later
  bare-32-hex aggregate_ids, F-060-09); the consumer's retry-everything error
  policy turned them into partition-blocking poison pills. Fix: real UUIDv7
  shapes asserted at generation + ack/count for unparseable records
  (`kafka.notifications.malformed`), unacked only for transient failures.
- ⚠️ **F-060-10/11** — duplicate-delivery IT: fixed await window flaked under
  load; the REAL bug was the custom ConsumerFactory dropping
  auto.offset.reset=earliest (client default latest silently skips pre-join
  sends). Suite-order changes behavior ⇒ suspect context caching, not timing.
- ⚠️ **F-060-12/13/14** — non-Kafka ITs leaked onto the LIVE compose broker
  (yml default = dev kafka), skewing drill baselines (+2 phantom rows in
  clean-room replay gate); pinning bootstrap dead in the base class then beat
  the subclass TC override (unreliable same-key @DynamicPropertySource order)
  and stalled publishes 5 s each, expiring matching offers. Final shape: pom
  systemPropertyVariables default all test JVMs to a dead broker AND disable
  publishing; KafkaIntegrationTest re-enables both via @DynamicPropertySource
  (documented to outrank system properties).
