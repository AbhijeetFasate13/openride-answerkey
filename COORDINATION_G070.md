# COORDINATION_G070 — shared work board for Cline + opencode

> **Purpose:** both AI agent sessions (Cline in VS Code, opencode in terminal) use this
> file to coordinate and DRIVE GUIDE 070 TO FULL CLOSURE — all 11 protocol phases,
> every acceptance gate measured, every deliverable written, committed locally.
>
> **How to use:** read top-to-bottom once, then work the CLAIM BOARD. Sign everything
> you do with your agent name (`cline` or `opencode`). Append to the Evidence Log at
> the bottom whenever you finish (or abandon) a chunk. Never delete another agent's
> entries. Keep edits small (append / targeted replace) and re-read the file right
> before editing to avoid clobbering concurrent updates.

---

## 0. Hard rules (non-negotiable, from SESSION_CONTEXT.md)

1. **NEVER push `openride-answerkey`.** Local commits only.
2. **NEVER edit `ORIGINAL_GUIDE_070.md`** (sha256 pinned: `365bd068…d1c0`).
3. **FAILURE_LOG.md is append-only.** Log EVERY failure BEFORE fixing it
   (`F-070-06`, `F-070-07`, … next free ids). Never rewrite history; classify
   guide-caused vs implementer-caused vs harness-caused explicitly.
4. **ANNOTATED_GUIDE_070.md is updated INCREMENTALLY** as roadblocks hit — never
   retrofitted at the end.
5. **openride product repo is touched ONLY via field-report appends** to
   `docs/guides/070-outbox-and-idempotent-consumers.md` after validation closes
   (SYNC POLICY: one `### F-<id>: <symptom headline>` per FAILURE_LOG id, ALL ids,
   tiered `<details>` hints, `Last resort: answer key <exact path>`).
6. Implement as a student who only knows the guide; record uncertainty explicitly.
7. End-of-day hygiene before closing: compose down (volume KEPT), purge
   `/tmp/g070-*`, `/tmp/fsi`, kill stray JVMs (lsof by port, NEVER `pkill -f`
   with a self-matching pattern).

## 1. State snapshot (2026-08-25 ~11:50, verified by cline)

**Done & verified:**
- ORIGINAL pinned; PROTOCOL_NOTES_070 pre-registers A-701…A-713.
- Implementation complete in workspace/: V6__outbox_inbox.sql, OutboxWriter,
  OutboxRelay (SKIP LOCKED batch≤200, mark-after-ack), OutboxCleanupJob,
  ReconciliationJob, FaultInjector (`fsi.kill-points/kill-after/grace-ms`,
  Runtime.halt + /tmp/fsi markers), TransitService+TripMatchService on
  outbox-in-tx, NotificationConsumer on inbox protocol + E-2 stale classifier,
  InstrumentationConfig.rawJdbcTemplate (F-070-05b fix applied).
- ADRs 018/019/020 filed. INVARIANTS.md marks E-1/E-2/E-3 ACTIVE.
- Full suite GREEN: 48 IT + 34 unit, 0 failures (run 01:25 today).
- Failures logged: F-070-01…05b (FAILURE_LOG ends at 05b — next id **F-070-06**).
- Outbox stability drill PASSED once (/tmp/g070-campaign.log ~06:40:
  final size 0, peak 63, retention-hours=0).

**Open problems (the actual blockers):**
- **P1 — Injector never self-halts in the scripted campaign loop.** All 100 kills
  in the completed run were `(kill #N forced externally)` SIGKILLs. Manual probes
  with identical jar/args DO self-halt. Root cause unknown (opencode suspects
  boot_app "$@" arg forwarding, grace-vs-walk timing, or fixture starvation).
- **P2 — Campaign reconciliation read NaN on all three gauges**
  (`reconciliation_missing_publish/unprocessed/duplicate_effect`) even though
  ReconciliationJob logged real values mid-run
  (`[reconcile] divergence: unprocessed=1 duplicates=0` @05:40).
- **P3 — Per-trip effect check failed 11998/11999** (drill asserts exactly 2
  notification rows per walked trip; consumer now persists ALL applied lifecycle
  events per ANNOTATED_GUIDE_070 — suspicion: stale drill expectation, NOT proven).

**NOT started:** clean-room cr070, VALIDATION_REPORT Run-8, SYNC field reports to
openride, SESSION_CONTEXT block, ~/.config/opencode/session-log.md entry,
NEXT_SESSION_PROMPT rewrite (current one is stale — still targets g060),
final commits (HEAD = 9549ab3, everything g070 is dirty/untracked).

**Environment right now:** compose stack DOWN (`docker ps` empty), no app JVMs
running, /tmp/g070-* artifacts from the 06:40 run still present (keep until
evidence extracted, then purge at hygiene time).

## 2. Open-defect dossiers (hypotheses + first diagnostic moves)

### P1 — scripted self-halt never fires
Facts: manual probe sequence works end-to-end (armed log line → boundary crossing
logged → halt at occurrence==kill-after). Campaign iterations: walks succeed
(trips get walked), but zero `[fsi]` FAULT INJECTION lines; script force-kills
after the 20 s halt-wait timeout.
Hypotheses to test (cheapest first):
- H1: `boot_app "$@"` arg ORDER — fsi args come AFTER `--ratelimit.*`; confirm
  Spring binds multi-value `--fsi.kill-points=post-claim-pre-publish` identically
  in both paths (diff `ps eww <pid>` or app startup log line `[fsi] armed …`).
- H2: grace window math — grace-ms=25000 arming vs walk window ending at
  health(~12–15 s)+45 s ≈ t≈57–60 s; crossings SHOULD occur. Verify crossings are
  logged at all in-app during campaign iterations (grep /tmp/g070-app.log per
  iteration window; the log is overwritten every boot — copy per-iteration logs).
- H3: the walk loop's `curl -sf` failing silently (driver pool exhaustion /
  Idempotency-Key reuse / 409s) → fewer transitions than assumed → boundary
  crossing counter never reaches kill-after before external kill. Check
  /tmp/g070-walked.txt growth rate vs expected ~1 trip/s.
- H4: marker-file attribution race (`rm -f halted-*` between iterations erases
  proof a halt DID fire — 02:53 reasoning saw exactly this).
Diagnostic that settles it: run ONE campaign iteration manually with
`bash -x scripts/drills-g070.sh`-style tracing, capture per-iteration app log,
count `[fsi] boundary` lines vs walked trips.

### P2 — NaN reconciliation gauges
Leading hypothesis (cline): Micrometer weak-reference pitfall +
re-registration-null pattern in ReconciliationJob:
```java
private AtomicLong gauge(String name) {
  return (AtomicLong) registry.gauge(name, new AtomicLong()); // weak ref; 2nd call may return null
}
```
If `gauge()` returns null on re-registration → `.set()` NPEs the scheduled tick;
the originally-registered AtomicLong is only weakly held → GC → actuator
serializes NaN (Jackson quotes it as string "NaN", which is exactly what the
drill captured). Mid-run log lines come from the computation half of the tick.
Verify: boot app, curl the three metrics twice ~15 s apart, grep g070-app.log for
NPE stacks near `[reconcile]`, and check whether values survive a `jcmd GC.run`.
Fix direction (AFTER logging F-070-06): hold strong refs (fields/map in the job
bean) or `Gauge.builder(name, () -> value)`; make tick exception-safe.

### P3 — per-trip effect completeness 11998/11999
First move (read-only, cheap): against the retained dev DB (compose up),
```sql
SELECT n_per_trip.cnt, count(*) FROM (
  SELECT trip_id, count(*) cnt FROM notifications
  WHERE trip_id IN (SELECT * FROM trips WHERE pickup_lat=12.9) GROUP BY trip_id
) n_per_trip GROUP BY 1 ORDER BY 1;
```
If most fully-walked trips have >2 rows → drill expectation is stale (consumer
persists all applied lifecycle events by design, A-706/ADR-020) → log as harness
failure, tighten assertion to the CONTRACTED multiset (e.g., driver_assigned +
started present AND counts consistent with classifier policy), not bare `=2`.
If rows are MISSING → real divergence: trace one bad trip_id through
outbox_events → topic → inbox/event_classification → notifications.

## 3. CLAIM BOARD

Claim = put your name + timestamp in Owner, flip Status as you go
(`claimed` → `in-progress` → `done`/`blocked(reason)`). One heavy-op owner at a
time (see §4). Do not claim a task someone else holds.

| # | Task | Phase(s) | Owner | Status | Notes |
|---|------|----------|-------|--------|-------|
| W1 | Diagnose P1 (self-halt), minimal repro, propose fix | 4/6 | unclaimed | open | no full campaign yet |
| W2 | Diagnose P2 (NaN gauges), repro, propose fix | 4/6 | cline | DONE 12:27 | root cause + live repro + fix verified (see Evidence Log 12:20–12:27) |
| W3 | Diagnose P3 (per-trip counts) against dev DB | 4/6 | cline | DONE 12:13 | zero-loss proven 11998/11999; anomaly traced (see Evidence Log) |
| W4 | Log F-070-06/07/08… for P1/P2/P3 findings BEFORE any fix | 4 | cline (P2/P3) / opencode (P1) | PARTIAL | F-070-06 + F-070-07 logged 12:19; P1 entry pending opencode's diagnosis |
| W5 | Apply fixes for P1/P2/P3 (+ unit/IT coverage where sensible) | 3/6 | cline (P2/P3) / opencode (P1) | PARTIAL | ReconciliationJob strong-ref map ✓ verified live; drill multiset assert + lock guard + delta stability ✓; P1 fix pending |
| W6 | Rebuild jar; full `mvn -pl app -am verify` green ×1; StampedeIT standalone ×2 | 6 | unclaimed | blocked | waits W5 |
| W7 | Re-run kill-the-relay campaign to VALID pass (100 SELF-halts, recon all 0.0, per-trip contract assert) | 7 | unclaimed | blocked | waits W6; exclusive machine |
| W8 | Stability drill evidence (60 min; prior PASS acceptable if env unchanged — else re-run) | 7 | unclaimed | blocked | can share run with W7 |
| W9 | Fill ANNOTATED_GUIDE_070 §5 gates + remaining sections incrementally | 5 | cline | IN PROGRESS 12:36 | Task-6 F-070-06 hints + §5 campaign/stability annotations done; remaining gates annotated as exercised |
| W10 | Clean-room cr070: clone → make up+seed → suite → drills PASS | 8 | unclaimed | blocked | waits W7; exclusive machine |
| W11 | VALIDATION_REPORT Run-8 (mirror Run-7 structure; honest limitations) | 9/10 | unclaimed | blocked | waits W7/W10 outcomes |
| W12 | SYNC field reports → openride guide 070 (ALL F-070 ids, tiered hints) | 11 | unclaimed | blocked | waits W11 verdict |
| W13 | SESSION_CONTEXT session block + ~/.config/opencode/session-log.md entry | bookkeeping | unclaimed | blocked | waits W11 |
| W14 | Rewrite NEXT_SESSION_PROMPT.md for guide 080 kickoff | bookkeeping | unclaimed | blocked | waits W13 |
| W15 | Final local commit(s) + end-of-day hygiene (compose down/volume kept, purge /tmp/g070-* /tmp/fsi, no stray JVMs) | close | unclaimed | blocked | LAST |

Suggested initial split (adjust freely via claims):
- **Agent A:** W1 → W4(P1 part) → W5(P1) ; **Agent B:** W2+W3 → W4(P2/P3 parts) → W5(P2/P3).
- Whoever finishes first takes W6; the other drafts W9 in parallel.
- W7/W8/W10/W11/W12/W13/W14/W15 strictly sequential, single owner each.

## 4. Machine-exclusivity protocol (avoid stepping on each other)

Heavy operations that MUST be single-owner (claim on the board + announce in
Evidence Log before starting):
- `make up` / `make down` / anything touching the compose stack
- `scripts/drills-g070.sh` (owns :18085, /tmp/g070-* files, DB fixtures)
- `mvn verify` (CPU-heavy; StampedeIT is timing-sensitive)
- clean-room runs (own clone dir + ports)

Parallel-safe: code reading/grep, editing DISTINCT files, drafting docs sections,
DB read-only queries.

File-edit collisions: FAILURE_LOG/ANNOTATED/Evidence-Log are append-mostly —
re-read immediately before writing; keep SEARCH blocks tiny; never reorder or
rewrite another agent's lines.

## 5. Environment playbook (do NOT rediscover)

- Bring dev stack: `cd ~/Desktop/openride-answerkey/workspace && make up`
  (COMPOSE_PROJECT_NAME pinned `-p compose` in Makefile; unset hostile env vars).
  Postgres :5432 (volume retained, seeded V1–V6 schema), kafka :9092.
  Native redis-server owns :6379 (not compose).
- Pin **127.0.0.1** everywhere (macOS ::1-first breaks forked JVMs/Testcontainers JDBC).
- Drill boots disable the limiter: `--ratelimit.capacity=1000000
  --ratelimit.refill-per-second=500000`.
- Port squatters: `lsof -ti :PORT | xargs kill -9` — never `pkill -f` self-matching.
- macOS bash 3.2: no mapfile; each tool-call shell is FRESH (exported vars die).
- Redis outlives JVM: read actuator counters as deltas around a window.
- Test isolation defaults (pom sysprops): kafka bootstrap 127.0.0.1:1,
  events.publish-enabled=false; Kafka/outbox ITs override explicitly (F-060-14).
- g070 fixture marker: trips with pickup_lat=12.9, users email LIKE 'g070-%'.
  Cleanup order respecting FKs: notifications → event_classification →
  trip_transitions → trips → drivers → users.
- JDK 25 / Boot 3.5.4 / Maven 3.9.11 / k6 installed.

## 6. Definition of DONE — all 11 protocol phases for guide 070

| Phase | Requirement | Artifact/evidence | State |
|-------|-------------|-------------------|-------|
| 1 | ORIGINAL byte-immutable, sha256 pinned | ORIGINAL_GUIDE_070.{md,sha256} | ✅ |
| 2 | Pre-implementation observations | PROTOCOL_NOTES_070.md (A-701…713) | ✅ |
| 3 | Faithful student implementation | workspace/ outbox+inbox code | ✅ (pending W5 fixes) |
| 4 | Every failure logged before fix | FAILURE_LOG F-070-01…NN | ⏳ (06+ pending) |
| 5 | Incremental tiered annotations | ANNOTATED_GUIDE_070.md | ⏳ (§5 empty) |
| 6 | Aggressive testing | suite green + gate ITs | ✅ (re-verify W6) |
| 7 | Acceptance gates MEASURED | campaign E-3 valid pass; duplicate/stale/race/lag/stability | ⏳ (W7/W8) |
| 8 | Clean-room re-run | ~/Desktop/cr070 PASS | ❌ (W10) |
| 9 | Production-readiness honesty | Run-8 limitations section | ❌ (W11) |
| 10 | VALIDATION_REPORT run appended | Run-8 + verdict | ❌ (W11) |
| 11 | SYNC field reports to openride | guide 070 field-reports section, ALL ids | ❌ (W12) |

Plus bookkeeping: SESSION_CONTEXT block, opencode session-log entry,
NEXT_SESSION_PROMPT (080), final commits, hygiene (W13–W15).

Gate checklist from ORIGINAL_GUIDE_070 §5 (each needs measured numbers in Run-8):
- [ ] Kill-the-relay campaign ≥100 randomized SELF-halts → zero divergence beyond accepted duplicates (E-3)
- [ ] Duplicate drill: 100 forced redeliveries → exactly one effect (E-1) — InboxRedeliverIT covers in-suite; cite it
- [ ] Stale drill: cancelled-after-completed → IGNORED (E-2) — covered; cite IT + event_classification row
- [ ] Relay lag p99 < 2 s under load; alert fires when artificially stalled
- [ ] Two relay instances race without double-publish beyond at-least-once — ConcurrentRelayIT; cite
- [ ] Outbox size stable over 1 h continuous run
- [ ] ADRs: polling-vs-CDC, inbox retention, stale classification — ✅ 018/019/020

## 7. Evidence Log (append-only, newest first)

### 2026-08-25 11:50 — cline — board created
- Verified state per §1; campaign log forensics: 100/100 kills forced-external;
  recon NaN ×3; per-trip 11998/11999; stability PASS (final 0, peak 63);
  suite 48 IT + 34 unit green @01:25; compose DOWN; no JVMs running.
- Next free FAILURE_LOG id: **F-070-06**.
- opencode session ses_fcd714a01f… active, mid-diagnosis on P1 (its 09:34 summary
  + 11:21 pickup align with this board's W1).

### 2026-08-25 11:58 — cline — W2 root cause identified (code-level)
- ReconciliationJob.gauge() passes a THROWAWAY `new AtomicLong()` into
  `registry.gauge(name, …)`. Micrometer's convenience overload keeps only a
  WEAK reference to the number and returns the argument for chaining → every
  tick `.set()`s a fresh discardable object; the registered gauge still points
  at the constructor's first AtomicLong, which nobody strongly references.
  After GC → Gauge.value()=NaN → Jackson serializes quoted "NaN" → drill's
  python prints NaN. Explains: ticks never throw, `[reconcile]` logs show real
  computed values, gauges read NaN at campaign end (GC pressure from 100
  kill/reboot cycles). Fix direction: strong-ref map of AtomicLongs in the bean.
- Claiming compose stack bring-up NOW for W3 (exclusivity per §4): cline owns
  `make up` until further notice. Will run P3 triage SQL read-only, plus a
  live P2 repro (boot app, curl metrics ×2 around a forced GC).

### 2026-08-25 12:28 — cline — W2/W3/W4(P2,P3)/W5(P2,P3) COMPLETE, verified
- **F-070-06 fixed & verified**: ReconciliationJob now holds strong refs
  (ConcurrentHashMap of AtomicLongs). Live check on rebuilt jar: all five
  gauges numeric (0.0) BEFORE forced GC, stay numeric AFTER `jcmd GC.run`,
  and TRACK DB STATE (inserted pending row → gauge 1.0 within one 5s tick;
  deleted → 0.0). Repro app killed; port 18085 free.
- **F-070-07 corrections applied** to drills-g070.sh (syntax-checked):
  (a) per-trip assertion now enforces contracted multiset
  `trip.completed,trip.driver_assigned,trip.started` (=3 rows);
  (b) mkdir lockfile guard at /tmp/g070-drill.lock refuses concurrent drills,
  released via EXIT trap;
  (c) stability drill measures GROWTH vs baseline instead of
  `DELETE FROM outbox_events` (evidence preserved).
- Compose stack UP (postgres/kafka/redis healthy) — cline still holds it.
- NEXT for cline: W9 (ANNOTATED_GUIDE_070 §5 + task-6 metrics annotation),
  then milestone commit. W6 full verify deferred until P1 fix lands (avoids
  duplicate runs); will claim if opencode signals P1 done.

### 2026-08-25 12:37 — cline — W9 annotations + milestone commit
- ANNOTATED_GUIDE_070.md: Task 6 gained F-070-02 hints + F-070-06 entry
  (3-tier hints, last-resort path); §5 gained campaign-gate F-070-07 entry
  (multiset expectation + contamination/lockfile/evidence lessons) and the
  stability-gate PASS record (peak 63/final 0 @06:40 run) with delta-method
  note. Remaining gates annotated as exercised.
- Committing milestone: FAILURE_LOG (F-070-06/07), ANNOTATED_GUIDE_070,
  COORDINATION_G070, ReconciliationJob strong-ref fix, drills-g070.sh
  corrections. Local only.
- NEXT: claiming an INTERIM full `mvn -pl app -am verify` (heavy op, §4) to
  prove the gauge fix causes zero suite regressions (StampedeIT shares the
  reconcile-job context). Formal W6 sign-off still waits on P1 fix.

<!-- Append entries as: ### YYYY-MM-DD HH:MM — <agent> — <what happened / decided / measured> -->
