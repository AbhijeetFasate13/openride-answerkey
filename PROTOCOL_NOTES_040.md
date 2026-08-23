# Validation Protocol Notes — Guide 040 (recorded BEFORE implementation)

Original: ORIGINAL_GUIDE_040.md · SHA256 e2ab1e7a…db25c (pinned)

## Claims to build

H3 candidate generation from guide-030 hot state (cell + k-ring 2), cheap-first
filtering (vehicle type / availability / freshness <60s), haversine scoring with
rating tiebreak ≤0.05, FOUR swappable reservation strategies behind one interface
(DB atomic CAS / optimistic version / Redis lease NX PX / pessimistic FOR UPDATE),
offer loop (≤15s hold, accept/decline/timeout ⇒ next candidate ⇒ EXPIRED),
contention harness (100 riders × 1..5 drivers, exactly-one-winner, losers <100ms,
20 runs × 4 strategies), benchmark table at 1×/10×/100× contention @500 concurrent,
T-1 zero double-assignments, lease-expiry + divergence drills, ADRs (strategy choice
citing own numbers; H3 resolution & radius).

## Prerequisites assumed

Guides 000/010/020/030 complete and committed. Dev stack compose Postgres+Redis;
NOTE native redis-server shadows :6379 on this host (F-030-03 decision stands:
app+tests stay on localhost:6379 = NATIVE instance). k6 v2.2.0 present. JDK 25.
ADRs filed so far: 002–010 → next is ADR-011 (matches the guide's forward reference
"resolution from ADR-011" — good sign the numbering was anticipated).

## Environment this run

Same Apple Silicon laptop. Spring Boot 3.5.4 servlet/Tomcat (maxConnections raised
to 20000 in workspace yml since F-030-05). Dev DB seeded 10k users / 2k drivers /
3k vehicles / 50k trip_requests.

## Objectively testable

1. Unit: known lat/lng → expected H3 cell; k-ring enumeration correct
2. IT: seeded hot state → only fresh (<60s) + matching vehicle type candidates
3. Deterministic tie-break scoring test
4. Trip lifecycle stub: create → MATCHING (minimal real states)
5. Contention harness PASS for EACH strategy: exactly-one-winner per driver,
   deterministic fast rejection, 20 runs each
6. Benchmark table published (throughput + p99 @ 1×/10×/100×)
7. E2e matching p99 ≤2s @ 500 concurrent incl. simulated accept latency
8. Candidate generation p99 ≤25ms
9. Drill (a): abandoned S3 lease self-heals within TTL
10. Drill (b): Postgres killed between S3 reserve and confirm → divergence
    documented + reconciled by lease expiry

## Ambiguities pre-registered (fix only when they bite)

- A-401: **S1 contradicts the contracted schema.** Guide's S1 sets
  `drivers.status='RESERVED'`, but V1 (guide 010 contract) CHECK-constrains status
  to OFFLINE/AVAILABLE/ON_TRIP. Later spec supersedes? or separate reservations
  table? Decision deferred until task 5; leaning V3 migration extending CHECK +
  adding columns. Record uncertainty explicitly either way.
- A-402: S2 needs a `version` column and every DB strategy needs somewhere to hang
  `trip_id` — neither exists in V1/V2. Migration required regardless of A-401.
- A-403: **No `trips` entity exists** — guide 010 built `trip_requests` only. The
  POST /api/v1/trips contract implies a new table/state set (MATCHING…). Relation
  between trips and trip_requests unstated; keeping them separate (FSM lands 050).
- A-404: Hot-state availability vocabulary is the pos-hash flag avail=1/0 (g030),
  DB says AVAILABLE — same two-vocabulary seam as F-030-04; one mapping function.
- A-405: Default search RADIUS value never stated ("radius contract" referenced but
  not given); H3 resolution chosen BY us in ADR-011 against that radius. Will pick
  res 8 (~460m edge) + k-ring 2 ≈ ~1.4km coverage unless it fails gates; justify.
- A-406: **Scale gap:** gate requires 5,000 AVAILABLE drivers; seeder creates 2k
  drivers all OFFLINE with NO hot-state presence. Need benchmark-specific seeding
  path (hot-state writer) without touching g010-contracted seed counts.
- A-407: Contention harness measurement point unstated: HTTP endpoints or direct
  service calls? Loser rejection "<100ms" — measured wall clock at harness level.
  Direct service-level calls keep the harness about RESERVATION concurrency, not
  HTTP plumbing; will do service-level unless gates demand HTTP.
- A-408: Benchmark contention levels 1×/10×/100× undefined — interpreting as
  riders-per-hot-driver ratio (100 riders ÷ {100, 10, 1} drivers).
- A-409: Offer-loop mechanics: who owns the 15s timer (in-process scheduler),
  re-reservation on timeout uses the SAME configured strategy, offer-response 409
  when expired/taken.
- A-410: Exit checklist says mark T-1 ACTIVE in INVARIANTS.md — that file lives in
  the PRODUCT repo which validation must never touch beyond field reports.
  Precedent from earlier guides: record proof method in answerkey report instead;
  log as intentional deviation if no better option emerges.
- A-411: S3 divergence drill semantics: "what state leaked and who repaired it"
  must be DOCUMENTED, i.e., written artifact expected, not just green check.
- A-412: com.uber:h3 version pin unspecified → latest stable at build time,
  recorded in pom.
- A-413: Loser response shape unstated (409 Conflict presumed via existing
  problems package); deterministic = same outcome for all losers of one driver.
- A-206 revisit (carried note): single-flight is per-JVM (cache layer); reservation
  correctness must NOT rely on it — T-1 must hold across JVMs. Contention harness
  stays single-process, but strategies S1/S2/S4 are DB-truth (multi-JVM-safe by
  construction) while S3's Redis lease is also cross-JVM. No change to A-206.

## Forcing-problem answers (in writing, §1)

- Check-then-act breaks even inside one transaction because under READ COMMITTED
  (PG default) both transactions' SELECTs see AVAILABLE before either UPDATE lands;
  the row lock serializes the WRITES but not the DECISIONS. SERIALIZABLE fixes it
  (SSI aborts one) at the cost of retries; SELECT FOR UPDATE (S4) fixes it cheaper
  by making the read itself take the lock.
- A lease is a lock with a server-side expiry: it bounds how long a crashed/dead
  holder can block progress, converting "lock forever" into "lock until TTL".
  Every distributed lock secretly wants one because holders die without releasing.
- Deliberately choosing a slower strategy: when the slow one is simpler to reason
  about / audit / recover (e.g., S4's single well-understood transactional path)
  and the reservation rate is far below the ceiling — correctness-under-audit can
  beat raw throughput.

## Success criteria

All 10 objective claims executed with evidence; failures logged before fixes;
harness artifact committed; benchmark table published in docs; T-1 proven across
20 runs × 4 strategies; clean-room pass; ANNOTATED_GUIDE_040.md updated
incrementally; report Run-5 appended; SYNC POLICY executed into openride guides;
session logged.
