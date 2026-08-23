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
