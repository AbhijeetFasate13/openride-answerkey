# ADR-014 — Intent/recovery design (outbox on-ramp)

Date: 2026-08-23 · Status: accepted · Run: guide 050 validation

## Context

Side effects must be recorded in the transition transaction but executed after
commit; a crash in the gap must resume exactly once per key, never resurrect
terminal trips. Property-based framework choice was also required this guide.

## Decision

- `pending_intents(trip_id, kind, payload, dedup_key UNIQUE, done)` rows are
  INSERTed inside the transition transaction (joined via the same
  TransactionTemplate — atomicity with status + audit + idempotency record).
- Post-commit execution: `TransactionSynchronization.afterCommit` drives the
  executor for that trip; effects happen only for committed transitions.
- Exactly-once claim: `intent_effects(dedup_key PK)` insert-on-conflict BEFORE
  performing the effect. Crash between claim and effect loses the effect
  (at-most-once from the claim's perspective) — chosen over at-least-once +
  idempotent receiver because the contracted drill counts executions.
  Full outbox semantics arrive with Kafka in guide 060/070.
- Startup recovery: ApplicationRunner re-drives `done=FALSE` intents through the
  same claim path; DB-unavailable boots SKIP recovery with a WARN instead of
  aborting startup (F-050-06 — readiness contract outranks recovery).
- Orphan latches: `idempotency_keys` rows stuck RUNNING >10 min are deleted at
  boot (crash between latch-insert and main tx leaves them behind).

## Crash windows named

1. Commit → intent execution: covered by recovery scan + dedup claim
   (drill (a): exactly-once asserted).
2. Inside the transition transaction: rollback on kill -9; retry succeeds;
   zero partial state (drill (b)).
3. Latch inserted → main tx never ran: RUNNING orphan → cleaned after grace
   window; waiters time out with 409 meanwhile.

## Property-testing framework choice

jqwik 1.9.2 is broken under Boot 3.5.4's managed junit-platform (any named
`@ForAll` fails to resolve, even minimal cases — F-050-04). Chose a seeded,
hand-rolled generator (`Random(20260823L)`, 10k sequences × length 1–6):
deterministic, fast enough (~10 min incl. container), shrinking sacrificed —
acceptable because the gate demands sequence volume + zero illegal persists,
not minimal counterexamples. Revisit if jqwik ships a compatible release.

## Consequences

- Effects are at-most-once across crash+recovery until 070 upgrades the claim
  into a transactional outbox with real delivery.
- Recovery skipping on dead DB means intents can age; the scan runs again every
  boot — durable truth stays in Postgres.
