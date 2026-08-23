# Guide 050 — Trip State Machine

> **Status:** ready
> **Est. effort:** 18–20 hours
> **Prerequisites:** guides 010, 040 (040 may follow this guide)

---

## 1. Goal & the forcing problem

**Goal:** the trip lifecycle as a *legal-transitions-only* state machine with
idempotent actions and crash recovery — the correctness spine every later feature
hangs on.

**The forcing problem:** a trip is money-in-motion before any payment exists. Three
corruption vectors:

1. **Arbitrary updates** — `UPDATE trips SET status = 'COMPLETED'` from any code path,
   for any reason, at any time. Nothing prevents `CANCELLED → COMPLETED` — a trip
   that both never happened and was paid for.
2. **Retries** — the driver app's "start trip" call times out on a flaky network and
   retries. Without idempotency: two starts, two audit events, maybe two fare
   computations.
3. **Crashes** — the process dies between "persist transition" and "execute side
   effect" (or vice versa). Recovery must resume from durable truth — never replay
   side effects, never resurrect terminal trips.

**Before you build, answer in writing:**
- Why is a DB CHECK constraint alone insufficient to enforce transitions?
- Where exactly can a crash insert itself between transition and side effect?
- What makes an action idempotent even when its HTTP response never reached the caller?

## 2. Research topics

Start from [`references/10-distributed-systems.md`](../references/10-distributed-systems.md),
[`references/03-postgresql.md`](../references/03-postgresql.md):

- Finite state machines in domain modeling — *transition tables vs enum guards*
- Idempotency keys, deeply — *storage of key→result, request hashing, concurrent
  duplicate keys (two requests, same key, neither finished)*
- Transactional boundaries around transitions — *what must be in the same tx as the
  status write? What must be outside it (and therefore needs recovery)?*
- Crash recovery patterns — *startup scans, intent records, outbox preview*
- Property-based testing — *generating random event sequences to hunt illegal states*

## 3. Contracts (fixed)

### States & legal transitions (complete table — no others)

```
REQUESTED        → MATCHING | CANCELLED_RIDER | EXPIRED
MATCHING         → DRIVER_ASSIGNED | CANCELLED_RIDER | EXPIRED
DRIVER_ASSIGNED  → DRIVER_ARRIVING | CANCELLED_RIDER | CANCELLED_DRIVER
DRIVER_ARRIVING  → DRIVER_AT_PICKUP | CANCELLED_RIDER | CANCELLED_DRIVER
DRIVER_AT_PICKUP → TRIP_STARTED | CANCELLED_RIDER | CANCELLED_DRIVER
TRIP_STARTED     → TRIP_COMPLETED
TRIP_COMPLETED   → (terminal)
CANCELLED_*      → (terminal)
EXPIRED          → (terminal)
```

### APIs (all actions idempotent via `Idempotency-Key` header — required)

```
POST /api/v1/trips/{id}/assign       {driver_id}
POST /api/v1/trips/{id}/arriving
POST /api/v1/trips/{id}/at-pickup
POST /api/v1/trips/{id}/start
POST /api/v1/trips/{id}/complete
POST /api/v1/trips/{id}/cancel       {by: RIDER|DRIVER|SYSTEM}
GET  /api/v1/trips/{id}              → {status, driver_id?, transition_log[]}
```

- Illegal transition → `409 Conflict` + problem+json naming current & requested state
- Same key replayed → stored original response returned verbatim (status code included);
  concurrent same-key duplicates → one executes, other waits & returns same result
- Every persisted transition appends to `trip_transitions(trip_id, from, to,
  actor, idempotency_key UNIQUE, occurred_at)` — the append-only audit log

### Persistence rules

- Transition + audit row + idempotency record: **one database transaction**
- Side effects (notifications etc.): recorded as intents in the same transaction,
  executed after commit; crash between commit and effect ⇒ startup recovery replays
  intents exactly once (per-key dedup) — this is the outbox pattern's on-ramp;
  full treatment arrives in guide 070
- Terminal states are immutable: no API or code path writes to them

## 4. Build tasks

1. Transition table as data (enum map), single `transit(tripId, target, actor, key)`
   entry point used by ALL endpoints — no direct status setters anywhere.
   *Check:* ArchUnit-style test — no other write path to the status column exists.
2. Idempotency store: `idempotency_keys(key PK, request_hash, response_status,
   response_body, status ENUM(RUNNING,DONE))`. Handle the concurrent-duplicate case:
   second request waits on first, then returns its stored result.
   *Check:* concurrent same-key test — identical responses, one execution.
3. Wire all seven endpoints through `transit` + idempotency.
   *Check:* replay each endpoint twice → byte-identical response, single transition row.
4. `trip_transitions` audit + GET exposes it.
5. **Property test:** random sequences of all actions against random initial states ⇒
   final state always reachable only via legal paths; illegal attempts always 409.
   Run ≥ 10k sequences.
6. Crash-recovery intents: `pending_intents(id, trip_id, kind, payload, created_at)`
   written in-tx; post-commit executor marks done; startup scan re-drives unfinished.
   *Check:* kill -9 drill below passes.
7. **Failure drills:** (a) kill -9 after commit, before intent execution → restart ⇒
   intent executed exactly once (dedup asserted); (b) kill -9 mid-transition
   transaction → rollback clean, retry succeeds; (c) cancel storm: 50 concurrent
   cancels on one REQUESTED trip → one 200, forty-nine 409s.

**Out of scope:** payments hooks, notifications delivery (intents are recorded, not
sent anywhere real until 060/070), pricing.

## 5. Acceptance gates

- [ ] **T-2 proven:** property test (≥10k random sequences) — zero illegal
      transitions persisted; all illegal attempts rejected deterministically
- [ ] **T-3 proven:** kill -9 drills (a) and (b) — resume-not-resurrect asserted;
      completed trip untouched by late retries
- [ ] Concurrent cancel storm → exactly one winner
- [ ] Idempotent replay: byte-identical stored responses across all endpoints
- [ ] Audit completeness: every status change has a transition row incl. actor+key
      (reconciliation query proves it)
- [ ] ADRs: *transition enforcement approach (constraint vs guard vs both)*,
      *intent/recovery design* — naming the exact crash windows each handles

## 6. AI guardrails

**Permitted:** "Review my transit() method for check-then-act races" · "My property
test found an impossible state — help me read the shrinking counterexample."
**Banned:** "Implement the state machine" · "Generate the idempotency store."

## 7. Exit checklist

- [ ] All gates checked; T-2/T-3 marked ACTIVE in INVARIANTS.md
- [ ] ADRs filed
- [ ] Journal: which crash window was hardest to close, and what closed it
- [ ] Compared with `main`
