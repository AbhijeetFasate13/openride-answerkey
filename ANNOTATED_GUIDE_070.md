# ANNOTATED_GUIDE_070 — Outbox & Idempotent Consumers

> Validation annotations for `ORIGINAL_GUIDE_070.md` (sha256 365bd068…).
> Updated INCREMENTALLY as roadblocks hit — never retrofitted. Format mirrors
> ANNOTATED_GUIDE_010–060. ⚠️ entries reference FAILURE_LOG ids (F-070-xx)
> and pre-registered ambiguities (A-7xx, PROTOCOL_NOTES_070.md).

## §3 Contracts

*(no roadblocks yet)*

## §4 Build tasks

### Task 1 (outbox migration)
- ⚠️ **F-070-01** — Jackson maps record components camelCase; contracted
  envelope keys are snake_case → relay parsed NOTHING and left every row
  pending. @JsonNaming(SnakeCaseStrategy) on EventEnvelope fixes BOTH
  directions.
- <details><summary>Hint 1</summary>If the relay claims rows but nothing reaches the broker, watch its "malformed row" warnings.</details>
- <details><summary>Hint 2</summary>Serialize one envelope by hand and compare key style against the payload column.</details>
- Last resort: answer key workspace/app/src/main/java/com/openride/common/events/EventEnvelope.java
- ⚠️ **F-070-03** — INSERT placeholder drift: (?, ?::jsonb, ?, ?::jsonb) casts
  aggregate_id as JSON instead of payload. Property gate caught it before ITs ran.
- Last resort: answer key .../OutboxWriter.java

### Task 2 (relay)
- ⚠️ relay holds batch locks across publishes (SKIP LOCKED keeps two relays on
  disjoint batches); crash between ack and mark rolls back marks = redelivery,
  exactly the contracted window.

### Task 3 (fault injector) — A-704: in-app armed halts (fsi.kill-points /
  fsi.kill-after), Runtime.halt() at boundary crossing + marker file for
  attribution; serves all later drills.

### Task 4/5 (inbox + stale classifier)
- ⚠️ notifications table now persists ALL applied lifecycle events (needed as
  the applied-log that E-2 classification compares against); g060's
  driver_assigned/started-only behavior superseded deliberately.

### Task 6 (reconciliation) / task 8 (cleanup)
- ⚠️ **F-070-02** — make_interval(hours => bigint) has no matching function;
  bind ?::int. The job's catch-all made it a silent no-op until assertions failed.
- <details><summary>Hint 1</summary>The cleanup ran "fine" for hours yet deleted nothing — where does its exception go?</details>
- <details><summary>Hint 2</summary>Postgres resolves named-argument functions by exact type; check what JDBC binds for a long.</details>
- Last resort: answer key workspace/app/src/main/java/com/openride/common/events/OutboxCleanupJob.java
- ⚠️ **F-070-06** — gauges registered via `registry.gauge(name, new AtomicLong())`
  report NaN after GC: Micrometer's convenience overload keeps only a WEAK
  reference and returns the argument for chaining, so per-tick `.set()` calls
  mutate throwaway objects while the registered value dies with nobody holding
  it strongly. Logs stay truthful; metrics lie — the campaign gate reads
  METRICS, so this silently voids E-3 evidence.
- <details><summary>Hint 1</summary>Your drill saw NaN but the app's own logs showed real numbers at the same time — which layer disagreed?</details>
- <details><summary>Hint 2</summary>Micrometer's gauge(Number) Javadoc says it holds the number weakly; who owns your AtomicLong after the constructor returns?</details>
- <details><summary>Hint 3</summary>Store the five AtomicLongs in a final map inside the bean; register each once from that strong reference.</details>
- Last resort: answer key workspace/app/src/main/java/com/openride/common/events/ReconciliationJob.java
- ⚠️ **A-708** — retention configurable; stability run uses short retention.

## §5 Acceptance gates

### Kill-the-relay campaign (≥100 randomized halts) / reconciliation zero-divergence (E-3)
- ⚠️ **F-070-07** — two harness defects surfaced on the first full campaign:
  (a) the per-trip completeness check asserted 2 notification rows per walked
  trip, but the g070 consumer deliberately persists ALL applied lifecycle
  events — a fully walked trip carries exactly 3 (driver_assigned, started,
  completed); assert the CONTRACTED multiset, not a bare count;
  (b) no single-instance guard existed, so overlapping campaign relaunches
  corrupted fixture/walked provenance (one trip showed temporally impossible
  transition ordering systemwide), and the stability drill's blanket
  `DELETE FROM outbox_events` destroyed relay evidence mid-campaign. Guard
  with a lockfile; measure stability as GROWTH over the window instead.
- <details><summary>Hint 1</summary>If ~every walked trip "fails" the effect check by exactly one row, suspect your expectation, not the consumer.</details>
- <details><summary>Hint 2</summary>Group notifications by event_type for g070 fixtures and compare against what the consumer persists by design.</details>
- Last resort: answer key workspace/scripts/drills-g070.sh
- Status: campaign re-run PENDING (blocked on fault-injector self-halt fix —
  see FAILURE_LOG F-070-08 when logged).

### Outbox size stable over 1h continuous run
- Measured PASS once (2026-08-25 ~06:40 run): growth-bounded, peak 63 rows,
  final 0 under continuous walk load with retention-hours=0. Re-measured via
  baseline-delta in the next clean run (F-070-07b correction).

*(remaining gates annotated as they are exercised)*
