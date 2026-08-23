# ADR-013 — Trip transition enforcement: constraint AND guard AND data table

Date: 2026-08-23 · Status: accepted · Run: guide 050 validation

## Context

The contract demands legal-transitions-only with no other write path, and asks
the ADR to name the approach (DB constraint vs application guard vs both) and
the exact failure each layer handles.

## Decision: ALL THREE layers

1. **Data table in the domain** (`TripStatus` enum map): the single source of
   truth for legality; `TransitService.transit()` is the only write path —
   enforced socially by code review AND mechanically by a source-law test
   (`FsmWritePathLawTest` greps compiled-source SQL: any
   `UPDATE trips SET … status =` outside TransitService fails the build).

2. **Application guard**: row-locked check inside the transition transaction
   (`SELECT status FROM trips WHERE id=? FOR UPDATE` → legality → UPDATE +
   audit + idempotency record atomically). Handles: TOCTOU races between
   concurrent actions on the same trip (cancel storm: 49 losers see the winner's
   committed state and 409 deterministically), plus rich problem+json errors.

3. **DB trigger** (`enforce_trip_transition()` BEFORE UPDATE, SQLSTATE 23514):
   backstop for anything that bypasses the app (psql fixes, future services,
   bugs). Handles: the "arbitrary updates" corruption vector from §1 — the one
   an application refactor could silently re-open.

## Crash windows each layer covers

- Between legality-check and status-write: covered by the same transaction +
  row lock (guard).
- Between status-write and audit-row: same transaction — impossible.
- After commit, before side effect: NOT this ADR's job → intents (ADR-014).

## Consequences

- V4 migrates legacy `ASSIGNED` rows to `DRIVER_ASSIGNED`; CHECK widened to the
  contracted 10-state vocabulary.
- The trigger duplicates the table in SQL; drift between them is caught by the
  exhaustive pairwise unit law (100 ordered pairs vs contract) — if someone
  edits one without the other, either the property test or a drill fails.
