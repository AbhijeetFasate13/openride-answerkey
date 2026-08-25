# PROTOCOL_NOTES — Guide 070 (Outbox & Idempotent Consumers)

Recorded BEFORE implementation, per protocol phase 2. ORIGINAL pinned:
`365bd068c45fe6628f7c2e90f56cdd4c3bfb8661af1f6ed4e66e95deb570d1c0`.

## Pre-registered ambiguities

- **A-701** Contract: outbox "replaces intent mechanism". But g050's drills
  (drills-g050.sh) assert on pending_intents/intent_effects rows and g050's
  NOTIFICATION intent is asserted exactly-once. Decision: migrate the
  PUBLISH_TRIP_EVENT intent kind onto the outbox (delete that path), KEEP the
  legacy NOTIFICATION intent machinery for g050 compatibility; document in
  annotated guide. Full intent retirement is deferred (noted as debt).
- **A-702** Envelope minting point: contract says payload holds the FULL
  envelope. Mint it INSIDE the business transaction (event_id, occurred_at
  fixed at commit time) so relay restarts republish byte-identical events and
  dedup keys are stable.
- **A-703** Relay topology: polling loop runs inside each app JVM (scheduled,
  SKIP LOCKED makes concurrent relays safe); "two instances race" gate = two
  app JVMs both relaying. No separate process this guide.
- **A-704** Fault injector shape: "proxy that kills the process" — implement
  as an in-app chaos hook (`fsi.*` properties): armed kill points
  (post-commit-pre-publish, post-ack-pre-mark), trigger count + arm via env/
  system property at boot; drill script boots app with the injector armed and
  SIGKILLs externally at the moment the hook reports the boundary was hit
  (marker file/log line). Serves all later drills.
- **A-705** Inbox DDL contradiction: `event_id VARCHAR PK` AND
  `UNIQUE (event_id, consumer)` — a bare event_id PK forbids multiple consumer
  groups sharing the table, which the UNIQUE constraint implies is intended.
  Deviation: PK(event_id, consumer). Documented here + ADR.
- **A-706** Stale-event classifier needs per-aggregate ordering, but the
  envelope carries no sequence number — only uuid-v7/occurred_at (approximate).
  Policy: notifications table records last applied lifecycle state per trip;
  classifier consults a policy table (ADR): terminal-state-later-events →
  IGNORED; record decision row. Approximate ordering accepted-for-now.
- **A-707** Reconciliation "vs topic tail": full topic replay comparison is
  heavy; implement as continuous job comparing outbox-pending counts, oldest
  unpublished age, inbox-vs-notifications divergence sampling; exposes
  reconciliation metric + log. Exact tail-diff documented as approximation.
- **A-708** Cleanup retention 24h contracted but the 1h stability gate needs
  observable cleanup: make retention configurable (`outbox.retention-hours`),
  stability run uses short retention to prove deletion works, contract value
  kept as default.
- **A-709** relay_lag_seconds = now() - min(created_at WHERE published_at IS
  NULL); batch_size histogram/gauge per poll cycle.
- **A-710** E-1/E-2/E-3 must be marked ACTIVE in workspace INVARIANTS.md with
  drill links at close.
- **A-711** Kill-the-relay campaign harness: sustained producer load (drill
  emitter from g060), ≥100 randomized kills across both fault points, then
  reconciliation must report zero divergence classes beyond accepted
  duplicate delivery.
- **A-712** trip.requested at creation: matching flow currently has NO
  transaction around insert+publish-intent. Outbox migration wraps creation +
  outbox insert in one tx (this is a correctness upgrade the guide demands:
  "business transition + outbox insert: one transaction").
- **A-713** Notifications effect vs inbox: consumer effect (INSERT notification)
  and inbox row MUST share one DB transaction (contract). Current consumer
  inserts directly; migrate to TransactionTemplate-wrapped handler.

## Environment pre-checks (standing facts applied)

- compose stack up again (pgdata volume retained: dev DB still seeded V1–V5);
  native redis owns :6379; COMPOSE_PROJECT_NAME pinned `-p compose`.
- 127.0.0.1 pinning, pidfile+lsof drill hygiene, no pkill -f self-match,
  non-retrying clients — carried lessons F-030-03/F-040-15/F-050-02/05/09/10.
- pom-level test isolation from live broker + events.publish-enabled=false
  default stays (F-060-14); outbox tests need it re-enabled like Kafka ITs.
