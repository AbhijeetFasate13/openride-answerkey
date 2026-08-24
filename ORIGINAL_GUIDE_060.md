# Guide 060 — Event Backbone (Kafka)

> **Status:** ready
> **Est. effort:** 15–18 hours
> **Prerequisites:** guides 050, 030

---

## 1. Goal & the forcing problem

**Goal:** introduce Kafka as the system's event backbone: versioned envelope, keyed
ordering, consumer groups with lag visibility, and the first real *consumer* that
turns trip events into driver notifications — plus replay tooling.

**The forcing problem:** after guide 050, every state change wants consequences
("notify driver", later: "record analytics", "move money"). Doing them synchronously
inside the request path couples fates: if notification is slow, trip completion is
slow; if it's down, trips can't complete. HTTP point-to-point makes it worse — N
services need N² wiring and everyone's availability becomes everyone else's problem.
An append-only log decouples producers from consumers in *time* (consumers read at
their own pace), *failure* (producer succeeds even while a consumer is down), and
*wiring* (new consumers subscribe without producer changes).

But Kafka introduces its own failures you must now own: duplicates on retry,
reordering across partitions, rebalance pauses, and lag as a new operational surface.

**Before you build, answer in writing:**
- Why does partition key choice determine ordering guarantees? What breaks if you
  key by random UUID?
- What happens to offsets during a rebalance, and why can a consumer re-process an
  offset it already handled?
- Why is "at-least-once" the only honest delivery promise over an unreliable network?

## 2. Research topics

Start from [`references/07-kafka-events.md`](../references/07-kafka-events.md):

- Topics, partitions, offsets — *the log model; why retention ≠ consumption*
- Consumer groups & rebalancing — *partition assignment, generation IDs, pause storms*
- Partition keys — *ordering per key; hot-key skew risk*
- Producer acks & retries — `acks=all`, idempotent producer, what each setting trades
- Schema evolution — *additive fields, versioning, backward compatibility rules*
- Consumer lag — *how to measure it, what it predicts*

## 3. Contracts (fixed)

### Event envelope (every event, every topic — validate with a shared test)

```json
{
  "event_id":     "uuid-v7 (time-ordered)",
  "event_type":   "trip.driver_assigned",
  "version":      1,
  "aggregate_id": "trip_01J9...", 
  "occurred_at":  "2026-08-22T09:30:00.123Z",
  "producer":     "app",
  "trace_id":     "<otel trace id>",
  "payload":      { }
}
```

### Topics

| Topic | Key | Events (initial) | Partitions |
|---|---|---|---|
| `trip.events` | trip_id | trip.requested, trip.driver_assigned, trip.started, trip.completed, trip.cancelled, trip.expired | 6 |
| `driver.events` | driver_id | driver.online, driver.offline, driver.offer_declined | 6 |

Partition count defended in ADR (throughput math required, not vibes).

### Wiring requirements

- Guide 050's intents now execute as: publish to `trip.events` (still exactly once
  per intent via the existing dedup — full outbox hardening is guide 070)
- New consumer: **notification module** — consumes `driver_assigned`/`trip.started`
  → writes `notifications` table (idempotent by event_id) — delivery channel is
  out of scope; persistence is the contract
- Producer config: `acks=all`, idempotent producer ON — justify both
- Consumer: manual offset commit AFTER successful handling; lag metric exposed per
  topic/partition
- Replay CLI: `make replay TOPIC=trip.events FROM=<ts>` — re-drive events through
  consumers (consumers' dedup makes this safe — prove it)

## 4. Build tasks

1. Kafka via compose + Testcontainers; produce/consume smoke.
   *Check:* round-trip integration test.
2. Envelope type + validation + shared producer wrapper (acks=all, idempotence).
   *Check:* unit tests reject malformed envelopes.
3. Hook trip transitions → events published post-commit via existing intent mechanism.
   *Check:* e2e test — complete a trip, assert event on topic with correct key/order.
4. Notification consumer group (manual commits, idempotent insert by event_id).
   *Check:* same event delivered twice → one notification row.
5. Lag metrics per topic/partition exposed at `/metrics`.
6. Ordering proof: test producing 1k events for ONE trip_id across producer restarts
   → consumer observes them in emit order. Then same for 1k DIFFERENT trip_ids →
   observe cross-key reordering is allowed (assert you understand why).
7. Rebalance drill: kill consumer mid-stream under load → group stabilizes, no event
   loss (dedup catches any reprocessing — count duplicates handled).
8. Replay tooling + drill: replay last hour of `trip.events`; notifications table
   row count unchanged (proves E-1 machinery before it's formally activated).

**Out of scope:** transactional outbox (070 hardens this properly — your current
intent-publish has a known gap; document it in your ADR as accepted-for-now),
exactly-once transactions (EOS), schema registry.

## 5. Acceptance gates

- [ ] Per-key ordering proven across producer restarts (test committed)
- [ ] Cross-key reordering observed and explained in writing
- [ ] Duplicate-delivery drill → zero duplicate effects (E-1 machinery working)
- [ ] Rebalance drill timeline published: kill → stabilize → zero loss
- [ ] Lag visible in `/metrics` under load; screenshot/table in PR
- [ ] Replay tool works; replay drill proves safety
- [ ] ADRs: *topic topology & partition counts (with throughput math)*, *producer
      reliability settings*, *the known dual-write gap deferred to guide 070*

## 6. AI guardrails

**Permitted:** "Why did my consumer stall after a rebalance? Here are the logs." ·
"Review my partition-count math for the throughput target."
**Banned:** "Set up Kafka for me" · "Write the consumer group."

## 7. Exit checklist

- [ ] All gates checked
- [ ] ADRs filed — the deferred-gap ADR must name its exact failure window
- [ ] Journal: what surprised you about rebalancing behavior
- [ ] Compared with `main`
