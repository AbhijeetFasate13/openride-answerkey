# Guide 070 — Outbox & Idempotent Consumers

> **Status:** ready
> **Est. effort:** 18–20 hours
> **Prerequisites:** guide 060

---

## 1. Goal & the forcing problem

**Goal:** close the dual-write gap left open in guide 060 with a transactional
outbox, and harden consumers into formally idempotent processors (inbox pattern).
After this guide, the database and the event stream can never silently disagree.

**The forcing problem:** guide 060's flow is `commit business state` then
`publish event` — two systems, no shared transaction. The failure window:

```
BEGIN; UPDATE trips SET status='COMPLETED'; COMMIT;   ✓
producer.send(PaymentCaptured...)                      ✗ process dies here
```

The trip is completed forever; the event never existed. No retry fixes it — the
code that knew to publish is gone. Every downstream consumer (notifications today;
**payments and analytics soon**) now lives in a fictional world. The gap also runs
the other way: publish succeeds, business tx rolls back → phantom events.

The cure is structural: write the *intent to publish* inside the same transaction as
the state change, and let a relay bridge to Kafka afterward. Then accept the
consequence honestly: relays deliver **at-least-once**, which makes duplicates normal,
which makes consumer dedup mandatory — not optional hygiene.

**Before you build, answer in writing:**
- Why can't the relay be exactly-once? What would it cost if it tried?
- Where exactly does the at-least-once boundary sit — producer ack? broker persist?
  consumer commit?
- Why must inbox dedup storage share fate with the effect it guards?

## 2. Research topics

Start from [`references/07-kafka-events.md`](../references/07-kafka-events.md):

- Transactional outbox — *schema, same-tx insert, relay strategies*
- Polling publisher vs CDC (Debezium) — *latency vs operational cost*
- Inbox / idempotent consumer — *dedup table design, unique constraints, cleanup*
- "Exactly-once delivery is a lie; exactly-once effect is achievable" — *where the
  effect boundary actually is*
- Outbox cleanup & growth — *why unrelayed rows alert, relayed rows expire*

## 3. Contracts (fixed)

### Outbox

```sql
outbox_events (
  id            UUID PK,
  aggregate_id  VARCHAR NOT NULL,        -- partition key
  event_type    VARCHAR NOT NULL,
  payload       JSONB   NOT NULL,        -- full envelope per guide 060 contract
  created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
  published_at  TIMESTAMPTZ             -- NULL = pending
)
-- index on (published_at) partial WHERE published_at IS NULL
```

- Business transition + outbox insert: **one transaction** (replaces intent mechanism)
- Relay: polls pending batch (`FOR UPDATE SKIP LOCKED`, batch ≤ 200), publishes,
  marks `published_at` after broker ack — crash between ack and mark ⇒ redelivery
  (this is the at-least-once you are accepting)
- Alerts: pending rows older than 30s = metric + log; older than 5 min = page-worthy

### Inbox (consumers)

```sql
processed_events (
  event_id     VARCHAR PK,               -- envelope event_id
  consumer     VARCHAR NOT NULL,         -- group name
  processed_at TIMESTAMPTZ DEFAULT now(),
  UNIQUE (event_id, consumer)
)
```

- Consumer protocol: within one DB transaction → insert inbox row (conflict ⇒ skip =
  already processed) + apply effect + commit → THEN commit offsets.
  Effect and dedup share fate; offset commit is last.

### Invariants activated by this guide's drills

E-1 (duplicates tolerated), E-2 (stale classified), E-3 (no silent divergence).

## 4. Build tasks

1. Outbox table + migrate guide 060's intent mechanism onto it. All trip transitions
   now emit via outbox-in-tx. *Check:* integration test — kill between commit and
   publish (simulated fault injection) → relay delivers later; zero loss possible.
2. Relay service: polling loop, SKIP LOCKED batching, mark-after-ack, metrics
   (relay_lag_seconds, batch_size). *Check:* unit test for concurrent relays (two
   instances, no double-publish beyond accepted at-least-once envelope).
3. Fault injector: proxy that kills the process at configurable points (post-commit/
   pre-publish; post-ack/pre-mark) — this tool serves every later drill too.
4. Convert notification consumer to inbox protocol. *Check:* force-redeliver same
   event 100× → exactly one row/effect.
5. Stale-event classifier: consumer receives `trip.cancelled` AFTER `trip.completed`
   → classify IGNORED (policy table), record decision. *Check:* out-of-order
   injection test asserts classification, not application.
6. Reconciliation job: compare `outbox_events` (all published?) vs topic tail vs
   processed_events → report divergence classes (MISSING_PUBLISH, UNPROCESSED,
   DUPLICATE_EFFECT). Runs continuously; exposes metric.
7. **Kill-the-relay campaign:** fault injector set to kill at EVERY step boundary,
   under sustained load, 100 kills → reconciliation reports zero divergence classes
   except accepted duplicate-delivery (which effects absorbed).
8. Cleanup: relayed rows archived/deleted after 24h; prove table doesn't grow
   unbounded in a 1h run.

**Out of scope:** Debezium deployment (ADR compares, doesn't build), Kafka EOS
transactions, multi-cluster replication.

## 5. Acceptance gates

- [ ] Kill-the-relay campaign (≥100 randomized kills): E-3 proven — zero divergence
      except documented duplicate deliveries
- [ ] Duplicate drill: 100 forced redeliveries → exactly one effect (E-1)
- [ ] Stale drill: late cancelled-after-completed → classified IGNORED (E-2)
- [ ] Relay lag p99 < 2s under load; alert fires when artificially stalled
- [ ] Two relay instances race without double-publishing beyond at-least-once bounds
- [ ] Outbox size stable over 1h continuous run
- [ ] ADRs: *polling relay vs Debezium CDC (with latency/ops tradeoffs)*, *inbox
      retention policy*, *stale-event classification policy table*

## 6. AI guardrails

**Permitted:** "Here's my fault-injection kill matrix — what windows am I missing?" ·
"Review my SKIP LOCKED query for lock starvation."
**Banned:** "Implement the outbox" · "Write the inbox protocol."

## 7. Exit checklist

- [ ] All gates checked; E-1/E-2/E-3 marked ACTIVE in INVARIANTS.md with drill links
- [ ] ADRs filed
- [ ] Journal: draw the exact failure windows your relay still has, post-campaign
- [ ] Compared with `main`
