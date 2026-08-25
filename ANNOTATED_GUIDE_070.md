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
- ✅ **MEASURED (Run-8, 2026-08-25)**: dev — **104 marker-verified randomized
  self-halts** (98 v3 + 6 top-up; both boundaries, killAfter∈[1..6], grace
  25 s, every death attributed by /tmp/fsi marker per F-070-08c); recon
  gauges MISSING_PUBLISH/UNPROCESSED/DUPLICATE_EFFECT all **0.0**;
  contracted-multiset zero-loss across **11,259 walked trips** (10,704+555).
  Honest gap: 2 of 100 v3 iterations were infra boot-failures (logged at
  the time); top-up covered the literal ≥100. Clean-room cr070: **30/30**
  self-halts, zero loss across 3,484 trips, drills 6/7 PASS lines green
  (scaled 30/15-min, disclosed in Run-8).

### Outbox size stable over 1h continuous run
- ⚠️ **F-070-12**: the original recycle branch minted fixtures forever and
  never walked — every earlier "bounded" PASS (incl. the ~06:40 peak-63 run)
  measured an IDLE system and is VOID as load evidence.
- ⚠️ **F-070-13**: inside long-lived drill shells the stability phase's own
  curls fail http=000 without reaching Tomcat; root cause open; routed around
  with dedicated scripts/stability-g070.sh.
- ✅ **MEASURED (Run-8)**: driver walked **7,291 trips @ ~2/s for 60 min,
  walk-failures 0**, outbox **final=3 peak=69**, consumer effects
  21,867/21,873 expected = **99.97 %** — first bounded-under-real-load
  measurement of this gate.

### Remaining gates (measured, cited in Run-8)
- E-1 duplicates → InboxRedeliverIT (100 redeliveries → 1 effect).
- E-2 stale → classifier IT + event_classification audit rows (ADR-020).
- Two-relay race → ConcurrentRelayIT.
- Relay lag/alert → in-suite gauge exercise; k6 p99 artifact deferred
  (Run-8 limitation).
- ADRs 018/019/020 filed.

*(remaining gates annotated as they are exercised)*
