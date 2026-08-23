# Validation Protocol Notes — Guide 050 (recorded BEFORE implementation)

Original: ORIGINAL_GUIDE_050.md · SHA256 b41e2792…f592f (pinned)

## Claims to build

Trip lifecycle as legal-transitions-only FSM (13-state contracted table),
single `transit(tripId, target, actor, key)` entry point, ArchUnit-style proof
that no other write path touches trips.status, idempotency store
(idempotency_keys: key PK, request_hash, response_status, response_body,
status RUNNING/DONE) with concurrent-duplicate waiting, seven endpoints wired
through transit+idempotency, byte-identical replays, trip_transitions append-only
audit exposed via GET, pending_intents outbox-preview written in-tx + post-commit
executor + startup recovery scan, property test ≥10k random action sequences,
kill -9 drills (a)(b), 50-way concurrent cancel storm (one 200 / forty-nine 409),
two ADRs (transition enforcement approach; intent/recovery design).

## Prerequisites assumed

Guides 000–040 closed. Workspace has: root aggregator pom, app module (Boot 3.5.4,
JDK 25), Flyway V1–V3, compose PG :5432 + NATIVE redis on :6379 (app targets native;
F-030-03 decision stands), Tomcat maxConnections=20000 (F-030-05), Lettuce pool
enabled (F-040-12), seeder + seed-hot/recycle-drivers harness scripts (g040),
matching module with S1 strategy chosen (ADR-012), offer loop with EXPIRED sweep.
ADRs filed: 002–012 → next free numbers are ADR-013 (transition enforcement)
and ADR-014 (intent/recovery). Property-based testing framework choice needed:
jqwik is the JVM-native default (guide 000 references list should cover it);
decision recorded in journal when picked.

## Environment this run

Same Apple Silicon host. Dev DB currently at contracted seed state (10k users /
2k drivers / 3k vehicles / 50k trip_requests) plus g040-era trips rows in
MATCHING/ASSIGNED/EXPIRED. k6 v2.2.0 present (not needed this guide).
Carried discipline: pidfiles not pkill -f; log failure BEFORE fix; hot state and
Postgres are two stores (FSM transitions must keep BOTH consistent — F-040-10).

## Objectively testable

1. Unit: transition table rejects every illegal (from,to) pair exhaustively
2. Unit: idempotency store — concurrent same-key duplicates execute once,
   both receive identical stored result (incl. non-200 stored statuses)
3. IT: replay each endpoint twice → byte-identical body+status, ONE audit row
4. IT: illegal attempt → 409 problem+json naming current & requested state
5. Property test ≥10k sequences: final state reachable only via legal paths;
   all illegal attempts 409; terminal states immutable
6. Drill (a): kill -9 after commit before intent execution → restart executes
   intent exactly once (dedup counter asserted)
7. Drill (b): kill -9 mid-transition-tx → rollback clean, retry succeeds
8. Cancel storm: 50 concurrent cancels on one REQUESTED trip → exactly one 200
9. Reconciliation query: every status change has a transitions row w/ actor+key

## Ambiguities pre-registered (fix only when they bite)

- A-501: **Status vocabulary collision.** V3 constrains trips.status to
  MATCHING/ASSIGNED/EXPIRED; guide 050 contracts a 10-state vocabulary where
  DRIVER_ASSIGNED replaces ASSIGNED and adds REQUESTED, DRIVER_ARRIVING,
  DRIVER_AT_PICKUP, TRIP_STARTED, TRIP_COMPLETED, CANCELLED_RIDER, CANCELLED_DRIVER.
  Later spec supersedes ⇒ V4 migration drops + rewrites the CHECK constraint.
  Existing g040-era rows (MATCHING/ASSIGNED/EXPIRED) must survive migration —
  decide: keep legacy literals valid in the constraint, or migrate ASSIGNED→
  DRIVER_ASSIGNED. Leaning migrate-data (cleaner FSM invariant surface).
- A-502: **Initial state.** Contract starts at REQUESTED but g040's create path
  inserts DEFAULT 'MATCHING'. No endpoint transits REQUESTED→MATCHING. Decision:
  create inserts REQUESTED, and either (a) an internal transit fires immediately
  when matching begins, or (b) assign() accepts REQUESTED|MATCHING as source.
  Must not violate "complete table — no others".
- A-503: **SYSTEM cancel target.** cancel body {by: RIDER|DRIVER|SYSTEM} but the
  contracted terminal states are only CANCELLED_RIDER / CANCELLED_DRIVER. Where
  does SYSTEM land? Options: map SYSTEM→CANCELLED_RIDER (arbitrary), add
  CANCELLED_SYSTEM (violates "no others"), or reject SYSTEM until later guide.
  Record decision + rationale when implemented.
- A-504: **Key/body mismatch semantics.** Same Idempotency-Key replayed with a
  DIFFERENT request_hash: return stored result anyway, or reject (4xx)? Guide says
  request hashing is a research topic but never states behavior. Standard industry
  answer: 422 mismatch. Pre-committing to 422 with problem+json unless it bites.
- A-505: **Assignment side-state.** assign(driver_id) legally implies the g040
  reservation machinery (drivers.status→RESERVED, reserved_trip_id, hot-state
  avail=0 — F-040-10 seam). Is driver-side state inside the SAME transition tx?
  Contract says "transition + audit + idempotency: one transaction" and is silent
  on driver updates. Leaning: driver updates join the tx (atomicity beats the
  outbox here; intents are for EXTERNAL effects only).
- A-506: **Property-test level.** 10k sequences via HTTP would take very long and
  entangle rate limiting (cap 50/s!). Leaning: drive the SERVICE layer (transit +
  idempotency) in-process for the 10k-sequence gate, plus a smaller HTTP-level
  smoke sequence. Rate limiter may need a test-profile override regardless.
- A-507: **Deterministic crash injection.** Drills require kill -9 at exact
  windows ("after commit, before intent execution"). Needs a test seam (property-
  gated pause/hook in the intent executor, same family as F-020-03's
  loader-delay seam). External SIGKILL of the IT JVM itself is not drivable from
  Maven; drill likely spawns/separates a helper process OR uses Runtime.halt()
  after arming the seam. Decide at task 6.
- A-508: **GET shape details.** transition_log[] element field names and actor
  vocabulary (wire RIDER/DRIVER/SYSTEM vs audit column values) unstated beyond
  {status, driver_id?, transition_log[]}. Choose snake_case JSON mirroring column
  names; document in annotated guide.
- A-509: **Waiter mechanism + key lifecycle.** "second waits & returns same
  result": implement as row lock on idempotency_keys (INSERT … ON CONFLICT DO
  NOTHING then SELECT … FOR UPDATE, poll/await DONE) — Postgres advisory locks
  are the alternative. TTL/cleanup of done keys unstated; dev scope: none.
  Watch Flyway-vs-CIC lesson (F-010-08): plain indexes only.
- A-510: **Expiry ownership.** g040's offer-timeout sweep wrote EXPIRED directly;
  under guide 050 law ("no direct status setters anywhere") the sweep MUST route
  through transit(). Refactor required; watch for the sweep's actor value
  (SYSTEM?) interacting with A-503.

## Risks carried from prior runs

- F-010-08: NO CREATE INDEX CONCURRENTLY in boot migrations (plain IF NOT EXISTS)
- F-040-04: nested @SpringBootTest classes MUST redeclare webEnvironment=RANDOM_PORT
- F-030-02/F-040-09..13: Redis TTL units (ms), refresher preserves avail
- F-001/F-004: root pom exists; failsafe bound for *IT classes
- F-005-style gate wording traps: read gates literally, note deviations honestly
