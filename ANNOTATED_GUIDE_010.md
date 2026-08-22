# Guide 010 — Modular Monolith Foundations (ANNOTATED)

> ⚠️ annotations added during validation (FAILURE_LOG F-010-01…07). Original text
> preserved in ORIGINAL_GUIDE_010.md (SHA256-pinned). Read that file for the clean
> spec; only deviations/hints appear here, section by section.

## §3 Schema contract — CITEXT

⚠️ **Validation note (F-010-02)**
Observed: V1 fails with `SQL State 42704 · type "citext" does not exist`.
Cause: citext is a contrib extension; the contract uses it but no step enables it.
Hint 1: what does a custom type need before first use?
Full fix: `CREATE EXTENSION IF NOT EXISTS citext;` as statement one of V1.

## §4 task 1 — Flyway wiring

⚠️ **Validation note (F-010-01)**
Observed: enabling Flyway breaks guide 000's DB-less tests (`flywayInitializer …
Connection to localhost:1 refused`).
Hint 1: Flyway runs on EVERY DataSource context — including deliberately-broken ones.
Fix: `spring.flyway.enabled=false` on those two test classes only.
Also: Boot ≥3 needs `flyway-database-postgresql` alongside `flyway-core`.

⚠️ **Validation note (task-1 carry-over)**
Root `pom.xml` already exists from Stage 0's F-001 fix — task 1's "root pom" is done;
extend rather than recreate.

## §4 tasks 2–4 — modules

⚠️ **Validation notes (choices the contract leaves open)**
- Persistence style unspecified → validation used plain JDBC + row mappers.
- POST /drivers creates the underlying user (drivers.id = users.id FK) via
  user module's api facade — the cross-module call ArchUnit permits.
- Blank-field and coordinate-range checks are explicit → 422 problem+json.
- Plate uniqueness is case-sensitive (VARCHAR UNIQUE); do NOT assert case-insensitivity
  in tests (validation initially got this wrong).
- App entry point moved to `com.openride.AppApplication` so component scan covers all
  modules; Stage-0 health endpoints relocated to `common.web`.

## §4 task 5 — cursor pagination

⚠️ **Validation note (F-010-04) — the subtle one**
Observed: walk over 1000 same-timestamp rows returned an empty page 2.
Cause: token timestamp serialized as epoch-MILLIS while Postgres keeps MICROSECONDS;
truncating the sort key skips every row sharing the truncated instant.
Hints: Hint 1 — print the raw token payload and compare with the DB column. Hint 2 —
millis vs micros. Full fix: serialize `Instant.toString()` (ISO, nanos), parse back;
and make sure the *token construction site* preserves precision too (the codec was
fixed but the repository still truncated — two bug sites, one root cause).

## §5 gates — load baseline

⚠️ **Validation note (F-010-06) — the big one**
Observed: p99 breached (142→746ms across runs); reads-only probe showed median 296ms;
pool 5→16 changed nothing; `EXPLAIN (ANALYZE)` of the unfiltered list query revealed
`Parallel Seq Scan + top-N heapsort over ~80k rows` — the contracted indexes cannot
serve the contracted endpoint. Fixed by V2 migration adding
`(requested_at DESC, id DESC)`. Post-fix: reads p99 **1.23ms**, writes p99 **3.17ms**,
checks 100% (30,001 requests). Iteration table: docs/loadtest/BASELINE.md.
Lesson: this gate exists precisely to catch the guide's own omission.

⚠️ **Validation note (F-010-05)**: seeding a dev DB that Stage-0 drills dirtied trips
Flyway's "non-empty schema, no history table" guard. `make seed` now resets via
`make nuke` first.

⚠️ **Validation note (F-010-07)**: never overlap app generations across a
`CREATE INDEX CONCURRENTLY` migration — the old JVM's lingering snapshot blocks the
build (pg_stat_activity → terminate stale backend).

## §5 gates — tooling traps

- k6 absent → `brew install k6` worked; scenario file ships at loadtest/baseline-500.js.
- In drill scripts, capture `docker compose ps -q postgres` BEFORE stopping — after
  stop, ps returns empty and "restart" silently no-ops.
- Time-box burst loops by SECONDS, not request counts: during an outage every serial
  curl eats its full connect-timeout (a 600-count loop becomes ~20 minutes).
