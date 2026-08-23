# ANNOTATED_GUIDE_050 — Trip State Machine

Annotations appended AT THE ROADBLOCK (mirrors 010/020/030/040 format). ⚠️ =
validation annotation. Failure IDs match FAILURE_LOG.md verbatim; ambiguities
A-5xx match PROTOCOL_NOTES_050.md. Hints escalate concept → mechanism →
concrete direction; full solutions only at last-resort pointers.

---

## §1 Goal & the forcing problem — no annotations

## §2 Research topics — annotations

⚠️ **F-050-04: jqwik cannot resolve ANY named `@ForAll` arbitrary under Boot
3.5.4** — even a minimal public class + public provider fails with
`CannotFindArbitraryException`. A learner following "property-based testing" as
a research topic loses hours to a dependency-version fight, not FSM logic.
Related: **A-506** — 10k sequences through HTTP would also trip the rate
limiter; drive the service layer instead.

<details><summary>Hint 1</summary>
First check whether the property framework works at all with a trivial smoke
test before wiring your real property.
</details>

<details><summary>Hint 2</summary>
If named arbitrary providers fail engine-wide, it is an junit-platform version
drift between the BOM and the engine, not your code.
</details>

<details><summary>Hint 3</summary>
A seeded java.util.Random loop over N sequences satisfies the gate
deterministically; you lose shrinking, which this gate does not require.
</details>

Last resort: answer key workspace/app/src/test/java/com/openride/trip/fsm/TripFsmPropertyTest.java

## §3 Contracts — annotations

⚠️ **A-501 (bites at task 1):** V3 constrains `trips.status` to
MATCHING/ASSIGNED/EXPIRED; this guide contracts a different 10-state
vocabulary. First transition write dies with SQLSTATE 23514.
Also **A-502**: no legal edge exists INTO MATCHING except from REQUESTED — but
guide 040's create path inserted MATCHING directly; creation must now insert
REQUESTED and immediately transit to MATCHING (actor SYSTEM).
And **A-505**: assign() touches only trips here; driver-side state stays owned
by the reservation layer.

<details><summary>Hint 1</summary>
Later specs extend earlier ones — same pattern as drivers.status gaining
RESERVED in guide 040.
</details>

<details><summary>Hint 2</summary>
Flyway checksums forbid editing V3; write V4. Remember F-010-08: plain CREATE
INDEX inside boot migrations, never CONCURRENTLY.
</details>

<details><summary>Hint 3</summary>
V4: widen the CHECK to the contracted vocabulary, migrate ASSIGNED→
DRIVER_ASSIGNED rows, and create trip_transitions / idempotency_keys /
pending_intents (+ an effect-claim table for exactly-once dedup).
</details>

Last resort: answer key workspace/app/src/main/resources/db/migration/V4__trip_fsm.sql

⚠️ **A-503: cancel {by: SYSTEM} has no contracted terminal state.** The table
has only CANCELLED_RIDER / CANCELLED_DRIVER; inventing CANCELLED_SYSTEM would
violate "no others", silently mapping corrupts audit truth. Decision: reject
SYSTEM with 400 problem+json until a later guide gives it semantics.

## §4 Build tasks — annotations

### Task 1 — transition table as data

⚠️ **Task-1 check trap:** an ArchUnit-only rule cannot see string SQL. The
workable law is a source-scan test asserting no `UPDATE trips SET … status =`
exists outside TransitService — beware matching `status` in WHERE clauses;
anchor on the SET clause (FsmWritePathLawTest).

Last resort: answer key workspace/app/src/test/java/com/openride/trip/fsm/FsmWritePathLawTest.java

### Task 3 — wire endpoints through transit + idempotency

⚠️ **F-050-02: every HTTP request from the forked IT JVM can die with
BindException "Can't assign requested address" on localhost.** macOS resolves
localhost to ::1 first right now; container-mapped ports are IPv4-only. curl
works, standalone JDK HttpClient works, Maven-forked clients fail. Fix: pin
127.0.0.1 everywhere (datasource URL + absolute request URLs). Note that
adding httpclient5 makes TestRestTemplate switch engines (see F-050-10 for the
consequence).

<details><summary>Hint 1</summary>
EADDRNOTAVAIL on CONNECT means unroutable destination/source, not port
exhaustion — try 127.0.0.1 vs localhost before anything else.
</details>

<details><summary>Hint 2</summary>
Check `dscacheutil -q host -a name localhost` ordering; pin the JDBC URL and
request URLs explicitly.
</details>

Last resort: answer key workspace/app/src/test/java/com/openride/common/AbstractIntegrationTest.java

⚠️ **F-050-03: your own tests will try illegal walks.** REQUESTED→
DRIVER_ASSIGNED is NOT an edge (must pass through MATCHING); trips seeded
directly at REQUESTED then assigned will 409 correctly. Audit-count assertions
must include every pre-walk transition row.

⚠️ **F-050-06: startup recovery must not abort boot when PG is down.** A
failing ApplicationRunner kills Spring Boot startup — breaking guide 000's
readyz-503 contract. Wrap recovery steps in try/catch + WARN; intents are
durable and re-scanned next boot.

### Task 6 — crash-recovery intents

⚠️ **A-507: deterministic kill -9 windows need seams.** Properties
`fsm.tx-pause-ms` (sleep inside the transaction before commit) and
`fsm.intent-pause-ms` (sleep in the executor before the effect) make both
windows drivable from a shell script. PIDFILE discipline ONLY — F-040-15.

⚠️ **F-050-05: orphaned unflagged JVMs squatting on the drill port poison
runs** — the flagged instance never serves; health checks pass against the
orphan; drills "pass"/"fail" against the wrong process. boot must kill any
lsof listener on the port, not just its own pidfile. pg_stat_activity showing
NO open transaction during the "pause" window proves you're hitting an orphan.

Last resort: answer key workspace/scripts/drills-g050.sh

### Task 7 — failure drills

⚠️ **Drill (a) mechanics:** complete → tx commits (intent pending, executor
paused) → SIGKILL via pidfile → restart clean → assert intent_effects count ==
1 (dedup), pending done=t, replay returns stored 200 verbatim, trip stays
TRIP_COMPLETED (resume-not-resurrect).
⚠️ **Drill (b) mechanics:** start with tx-pause armed → SIGKILL mid-pause →
status unchanged after restart (rollback), retry succeeds, exactly one
TRIP_STARTED audit row.

## §5 Acceptance gates — annotations

⚠️ **T-2 runtime budget:** the 10k-sequence service-level property run takes
~10 minutes (150k statements incl. per-sequence fixtures). Budget CI time or
trim fixture churn; do NOT trim below 10k sequences — that is the gate.

⚠️ **Rate-limit interactions:** any endpoint test firing bursts inherits guide
020's limiter (cap 50/s per X-Api-Key). Spread distinct X-Api-Key values across
storm threads (cancel storm!) or the limiter 429s pollute your counts.

## §6 AI guardrails — no annotations

## §7 Exit checklist — journal entry

**Which crash window was hardest to close:** drill (a)'s "after commit, before
intent execution". Not because of concurrency — because of *proof*: the
executor needed a pause seam long enough to kill -9 reliably, the claim table
had to make "exactly once" ASSERTABLE rather than assumed, and two harness
failures (orphaned JVM serving the port — F-050-05; recovery aborting dead-DB
boots — F-050-06) each produced false verdicts before the honest one. What
closed it: instrument until the timeline is visible (per-request decision logs
with timestamps), fix process hygiene, then let the drill speak.
