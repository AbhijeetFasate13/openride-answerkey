# Invariants — answer-key activation status

Mirrors `openride/docs/invariants/INVARIANTS.md`; this copy tracks which laws
are ACTIVE (proven by executed gates in THIS reference implementation).

## Trips

### T-1 — One driver, one trip — **ACTIVE** (guide 040)
Proof: contention harness, 20 runs × 4 strategies × 100 riders — zero double
assignments; deterministic loser rejection <100ms. See ADR-012 and
docs/matching/benchmark.md.

### T-2 — Only legal transitions — **ACTIVE** (guide 050)
Proof layers (ADR-013: constraint AND guard AND data table):
- App: `TripStatus` transition map + `TransitService` row-locked legality check
  (single write path; source-law test FsmWritePathLawTest).
- DB: `trips_status_check` vocabulary + `enforce_trip_transition()` trigger
  rejecting illegal pairs at SQLSTATE 23514.
- Property gate: 10,000 random action sequences × 3 trips (seeded Random(42)),
  9,474 applied transitions, zero illegal persists, audit-row completeness
  asserted per sequence (`TripFsmPropertyTest`).

### T-3 — Crash recovery resumes, never resurrects — **ACTIVE** (guide 050)
Proof: scripts/drills-g050.sh
- (a) kill -9 after commit / before intent effect → startup recovery executes
  the intent exactly once (`intent_effects` dedup = 1), late replay returns the
  stored 200 verbatim, trip stays TRIP_COMPLETED.
- (b) kill -9 mid-transition transaction → clean rollback, retry succeeds,
  exactly one TRIP_STARTED audit row.

## Events

### E-1 — Duplicates tolerated — **ACTIVE** (guide 070)
Proof: InboxRedeliverIT forces 100 redeliveries of one envelope → exactly one
notification effect + one inbox row (PK event_id+consumer, effect and dedup
share one tx, offset commit last). Kill-the-relay campaign absorbs all
duplicate deliveries. See ADR-019.

### E-2 — Stale events classified, not applied — **ACTIVE** (guide 070)
Proof: stale-cancelled-after-completed injection → classified IGNORED in
event_classification, zero state change. Policy table in ADR-020.

### E-3 — No silent divergence — **ACTIVE** (guide 070)
Proof: kill-the-relay campaign (drills-g070.sh): ≥100 randomized halts at
relay boundaries under sustained load → reconciliation reports zero
MISSING_PUBLISH / UNPROCESSED / DUPLICATE_EFFECT beyond accepted duplicate
delivery.
