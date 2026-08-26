# SESSION_CONTEXT — read me first if you are a new AI agent session

## Mission (two-layer)

1. **Product**: `~/Desktop/openride` (public repo) — learn-by-building curriculum,
   16 guides, references library. DONE through Stage 0 + full guide authoring.
2. **Validation project** (THIS repo): `~/Desktop/openride-answerkey` — validate the
   OpenRide guides by implementing them faithfully per an 11-phase protocol,
   producing ORIGINAL/ANNOTATED guides, FAILURE_LOG, VALIDATION_REPORT, and a
   reference implementation ("answer key"). **Local only — NEVER push this repo.**

## The protocol (abbreviated — full text was supplied by the user)

Preserve ORIGINAL_GUIDE.md byte-immutable → pre-implementation observations in
PROTOCOL_NOTES.md → implement as a student who only knows the guide → STOP and log
every failure to FAILURE_LOG.md BEFORE fixing (never rewrite history; distinguish
guide-caused vs implementer-caused) → annotate the guide with tiered hints → test
aggressively → clean-room re-run → production-readiness honesty → VALIDATION_REPORT.

## Repo map

```
ORIGINAL_GUIDE.md      immutable (sha256 pinned in ORIGINAL_GUIDE.sha256)
ANNOTATED_GUIDE.md     guide + ⚠️ validation annotations w/ tiered hints
FAILURE_LOG.md         append-only failure record (F-001…F-006 so far)
VALIDATION_REPORT.md   final audit for Guide 000
PROTOCOL_NOTES.md      Phase-2 observations recorded BEFORE implementation
SESSION_CONTEXT.md     this file
workspace/             the reference implementation ("answer key")
  ├── pom.xml          ROOT aggregator (added due to F-001)
  ├── app/             Spring Boot 3.5.4 / Java 21 app + 8 tests
  ├── deploy/compose/dev.yml · scripts/{verify-env,verify-stage0}.sh
  └── .github/workflows/ci.yml
```

## State: what is DONE

- **Guide 000 validated end-to-end.** All 11 phases executed. All acceptance gates
  pass incl. failure drill #1 (readyz 503 during DB outage, ~6s recovery without app
  restart) and real SIGTERM drill (in-flight 200, exit 4s). Clean-room clone PASS.
  Report: VALIDATION_REPORT.md (verdict: usable-with-traps).
- Failures logged: F-001 (guide error: make test needs root pom), F-002 (guide
  ambiguity: JSON-log gate), F-003 (impl mistake: HttpStatusCode), F-004 (impl
  mistake + missing instruction: *IT needs failsafe binding), F-005 (guide error:
  `make up --wait` syntax), F-006 (deviation: no push allowed → CI verified locally).

## Rules for continuing

1. One guide per validation run is realistic; do NOT batch loosely — rigor over speed.
2. For each new guide N: `cp ~/Desktop/openride/docs/guides/NNN*.md ORIGINAL_GUIDE_NNN.md`
   (+ sha256 file), fresh PROTOCOL_NOTES_NNN.md BEFORE implementing, prefix failures
   F-0NN-xx, extend ANNOTATED_GUIDE (one file per guide or one combined — pick and
   stay consistent), append a dated section here at session end.
3. Student workspace per guide lives under workspace/ (continue same repo; commit
   after each gate milestone). The openride product repo is modified in EXACTLY ONE
   way (see rule 6): appending Field-reports sections to its guides. Never touch any
   other openride file as part of validation.
4. NEVER push openride-answerkey. NEVER edit ORIGINAL_GUIDE*.
5. If uncertain whether guide-bug or own-mistake: record uncertainty explicitly.
6. **Field-report protocol (mandatory, every guide, every session):** when a guide's
   validation closes, append a "Field reports (from real builds)" section to
   `~/Desktop/openride/docs/guides/<nnn>*.md` — one `### F-<id>: <symptom headline>`
   entry per FAILURE_LOG failure, with escalating spoiler-safe hints inside
   `<details><summary>Hint N</summary>` blocks (concept → mechanism → concrete
   direction) and a `Last resort: answer key <exact path>` pointer. IDs must match
   FAILURE_LOG verbatim. Full format spec lives in openride AGENTS.md
   ("Validation-hint protocol"). Rationale: the learner replays each guide and hits
   the same failures; hints let them fail→realize→internalize→retry incrementally
   without spoilers. Guides 000/010/020/030 are done — continue the pattern for 040+.

## Environment facts

macOS darwin · Apple Silicon · Docker Desktop (compose v2.40) · JDK **25** LTS
(contract allows ≥21) · Maven 3.9.11 · git 2.42 · jq present (/usr/bin/jq) ·
k6 NOT installed · Spring Boot chosen: 3.5.4 · dev deps live in compose project
name "compose" (containers compose-postgres-1 / compose-redis-1).

## Queue: remaining validations, in order, with known heads-ups

| # | Guide | Heads-up from Stage-0 findings |
|---|---|---|
| next | **010 Modular Monolith** | root pom ALREADY exists (F-001 carry-over) — guide 010 task 1 must be adapted/annotated accordingly; CITEXT needs `CREATE EXTENSION citext` in migration; gen_random_uuid() builtin on PG16 ✓; needs ArchUnit dep; load tool = "k6 or equivalent" (k6 absent — either brew install or justify alternative); seeder sizes contracted (10k users etc.) |
| then | 020 Caching | Redis usage enters app first time; single-flight self-build before reading Caffeine |
| then | 030 Realtime | biggest engineering lift so far; concurrency-model spike REQUIRED data artifact; soak rig needed |
| then | 040 Matching | four reservation strategies + contention harness; T-1 activation |
| then | 050 Trip FSM | property-based testing framework choice needed |
| then | 060 Kafka | Testcontainers kafka; ordering/rebalance drills |
| then | 070 Outbox | fault-injector tooling; E-1/E-2/E-3 activations |
| then | 080 Payments | flagship; M-* activations; mock PSP profiles; recon engine |
| then | 085→140 | resilience, ClickHouse, SLOs, ladder (needs k6!), K8s ministack (k3d install needed), chaos (Chaos Mesh needs cluster), 100k campaign |

## Session log (append one block per session)

### Session 1 — 2026-08-22
- Created validation repo; validated Guide 000 through ALL 11 phases; deliverables
  complete; clean-room PASS; 6 failures logged (3 guide-caused). Committed through
  "final: report+context" (see git log).

### Session 2 — 2026-08-23
- Validated Guide 010 end-to-end (all phases). 8 failures logged (F-010-01..08),
  4 guide-caused incl. F-010-06 design flaw caught by the guide's own load gate.
- Reference implementation now: 4 modules + common, V1/V2 migrations, ArchUnit law,
  seeder (make seed), k6 baseline scripts, verify-guide010.sh drill, ADRs 002–005,
  ANNOTATED_GUIDE_010.md, report Run-2 section.
- Environment additions: k6 installed via brew. Dev DB seeded (50k trips).
- KEY LESSON for next sessions: never put CREATE INDEX CONCURRENTLY in boot-time
  Flyway migrations (self-deadlock, F-010-08); when bash-tool commands time out,
  hunt orphaned child JVMs before retrying.
- Queue: 020 next (caching) → 030 realtime (needs WS rig) → 040 matching…

### Session 3 — 2026-08-23 (guide 020, ~90% complete — HANDOFF TO SESSION 4)

**Status:** Guide 020 implementation and ALL acceptance gates measured and PASSING.
Committed through "guide010 validation complete" + partial guide-020 work (uncommitted
changes remain: BASELINE.md g020 section needs rewrite, cache-mix.js regenerated,
[rl] log line removed, ADR-006/007 written but not yet committed).

**What is done (verified this session):**
- Redis cache-aside (user 300s±10%, driver 120s, negative driver 60s), SingleFlight,
  Lua token-bucket limiter, RateLimitFilter with contracted headers.
- All ITs green after cleanup: 9 classes / 15 tests, 0 failures (`mvn -pl app -am verify`).
- Two-replica drill `scripts/verify-guide020.sh` PASS (56 allowed / 104 rejected,
  split 54/50 across :8080/:8081).
- **Benchmark (CONTRACTED mix — universe 1000 keys, top 5% take 40%, 500 rps, 45s):**
  - Run A (limiter off via CLI overrides): p99 **0.99ms**, ratio **99.96%**
    (22496 hit / 8 miss deltas), checks 100%.
  - Run B (production limiter ON, unique X-Api-Key per VU): p99 **0.72ms** →
    limiter overhead ≈ 0 (gate ≤3ms). All three §3 non-functional gates PASS.
- ADR-006 (cache strategy) + ADR-007 (rate limiting) written in docs/adr/.
- `[rl]` diagnostic log + unused Logger removed from TokenBucketRateLimiter.

**REMAINING WORK for session 4 (in order):**
1. **Rewrite the guide-020 section at the bottom of `workspace/docs/loadtest/BASELINE.md`**
   — it currently documents an EASIER mix (95/5 single-hot-key @ 400rps) that predates
   implementing the contracted mix. Replace with Run A/B numbers above; keep the method
   notes (limiter-override rationale, Redis-persistence caveat) and drill paragraph;
   add Run B overhead row.
2. Write `ANNOTATED_GUIDE_020.md` at repo root — follow ANNOTATED_GUIDE_010.md format;
   annotate F-020-01(+correction)→§4 task1, F-020-02/03→task5/§5 stampede gate,
   F-020-04→task6, F-020-05→§5 rate-limit drill, F-020-06→harness hygiene; note
   contract quirk A-203 from PROTOCOL_NOTES_020.md (invalidation contract references
   mutation paths that don't exist yet — only creates; evict wired at register/addVehicle).
3. Append VALIDATION_REPORT.md "Run 3" section (mirror Run 2 structure; verdict PASS).
4. Clean-room verification (protocol phase 11): fresh clone of workspace into
   ~/Desktop/cr020/, run make up + migrate + seed + verify-guide020.sh + mvn verify.
   MUST unset COMPOSE_PROJECT_NAME or rely on Makefile's `-p compose` pin (F-020-06);
   port 5432 exclusivity: stop dev stack first if compose conflicts.
5. Final local commit(s). NEVER push openride-answerkey.

**Environment gotchas learned this session (add to your mental model):**
- macOS has NO `setsid`; plain `nohup java -jar ... &` DOES survive across tool calls.
- The app's own limiter throttles warm-up scripts (cap 50/refill 25): pace warm-ups OR
  boot with `--ratelimit.capacity=1000000 --ratelimit.refill-per-second=500000`.
- **Redis outlives the JVM** (dev container persists keys): read actuator counters as
  DELTAS around a measured window, never absolutes; leftover warm keys from earlier
  runs explain "impossible" hit counts.
- Benchmark ids live in /tmp/g020-universe.txt (1000 seeded user ids), regenerated via
  psql if missing; loadtest/cache-mix.js embeds them and supports RATE / DURATION /
  RATE_KEY_MODE env vars.
- App instance pid 88906 may still be running on :8080 with production config — kill
  before clean-room app boot.

**Failure IDs:** F-001..006 (g000), F-010-01..08 (g010), F-020-01..06 (g020).
Queue unchanged: 030 realtime next → 040 matching → 050 trip FSM …

### Session 4 — 2026-08-23 (guide 020 CLOSED — handoff complete)

Finished the Session-3 remaining-work list, in order:
1. BASELINE.md guide-020 section rewritten with contracted-mix Run A/B numbers
   (Run A: p99 0.99ms / ratio 99.96%; Run B: p99 0.72ms → limiter overhead ≈0);
   old easier-mix table removed, method notes + drill paragraph kept.
2. ANNOTATED_GUIDE_020.md written at repo root (F-020-01..06 mapped to sections,
   A-203 quirk documented, environment traps pre-loaded).
3. VALIDATION_REPORT.md "Validation Run 3" appended — verdict: guide 020 CLEAN
   (zero guide-caused failures; two harness "submission ≠ concurrency" lessons).
4. Clean-room PASS: fresh clone ~/Desktop/cr020 → make up → make seed (V1+V2 on
   empty schema; counts exact 10k/2k/3k/50k) → verify-guide020.sh PASS (57 allowed /
   103 rejected, both replicas 429) → mvn verify BUILD SUCCESS (11 unit + 15 IT).
5. Committed as 0b57045 + this docs commit. NEVER pushed.

Environment incidents this session:
- Docker Desktop daemon was DOWN at clean-room start (socket gone); `open -a Docker`
  recovered it in ~20s. All containers had exited with it (clean slate, actually
  convenient). Host :8081 freed by user stopping the bugtracking user-service stack.
- Orphaned g020 app JVMs (88906 etc.) killed before clean room per handoff.

State for next session: guide 020 FULLY closed. Queue: **030 Realtime next**
(biggest lift so far — WS rig + concurrency-model spike REQUIRED data artifact),
then 040 matching → 050 trip FSM → 060 Kafka … cr020 clone can be deleted or kept.

### Tooling decision — AWS emulation (recorded 2026-08-23, applies to 085+ phases)

If any later guide phase introduces AWS-dependent infrastructure (S3-style storage,
SQS/SNS, Secrets Manager, Step Functions, …), use **MiniStack** (`ministackorg/ministack`,
MIT, https://ministack.org/docs/) as the local emulator — 85 service modules + CFN engine.

- Java integration via official Testcontainers module `org.ministack:testcontainers-ministack`
  (pin 0.1.5 / image tag 1.4.21) → `MiniStackContainer`, same pattern as our
  Postgres/Redis IT containers. Default creds test/test, region us-east-1;
  use `forcePathStyle(true)` for S3.
- Adopt at the FIRST phase that consumes an AWS service — not retroactively.
  Phases 000–020 have zero AWS surface; nothing to emulate there.
- Before trusting an operation in a gate test, check https://ministack.org/docs/limitations
  (stored-but-not-dispatched gaps exist per service).
- `withRealInfrastructure()` mounts the host Docker socket into the container —
  acceptable on a dev machine, do NOT enable on shared CI runners.
- Repo cloned at ~/Desktop/ministack for reference (upstream, unrelated to answer-key).
- ⚠️ NAME COLLISION: queue line "K8s ministack (k3d)" below refers to a lightweight
  Kubernetes stack — UNRELATED to this MiniStack AWS emulator. Do not conflate.

### Session 5 — 2026-08-23 (guide 030 CLOSED — clean-room PASS)

Implementation + all gates measured PASSING at contract scale:
- Spike artifact (task 1): docs/spike/concurrency-spike.md → ADR-008 (virtual
  threads chosen; latency parity w/ Netty, mem/conn 174KB vs 73KB @1k)
- Gateway built: WS ingest (X-Driver-Id auth-lite), global bounded queue w/
  OLDEST-first shedding, Lua atomic monotonic-ts+GEOADD+PEXPIRE writes, coalesced
  acks (1s) + pings (15s) + idle backstop, PG-first durable flips bypassing the
  droppable queue, nearby = GEOSEARCH + PIPELINED hash fetches, six metrics
- Ladder PASS: 1k/5k/10k conns — 10k held 600s, 6.007M frames, ZERO drops,
  ingest avg ~93µs (gate ≤100ms)
- Nearby keep-alive p99 ~10ms (gate ≤20ms) after F-030-06 N+1 fix
- Soak 30min@5k×5k/s PASS: fds constant 5084, heap sawtooth flat, no leak
- Drills ALL PASS (scripts/drills-g030.sh, isolated redis :6390): fail-closed
  nearby on redis kill + clean recovery; bounded shedding no-OOM; flips 5/5
  durable under overload; dead TCP client reaped in ping window
- Failures F-030-01..07 logged before fixes (07 = wsContainer broke headless
  seeder, caught BY clean-room; fixed via ConditionalOnWebApplication(SERVLET))
- ADRs 008/009/010 filed · report Run-4 appended · annotated guide updated
  incrementally per roadblock
- Clean-room ~/Desktop/cr030: clone → up+seed ✓ → mvn verify 20/20 ✓ → 10k rung ✓

KEY LESSONS: lsof -i :PORT first when state "vanishes" (native redis shadows
compose loopback — F-030-03); Tomcat maxConnections default 8192 wall; PEXPIRE
is milliseconds; wire-vs-storage status vocabularies need ONE mapping; jcmd
Thread.dump_to_file JSON for parked VTs; rigs must count SUCCESSFUL connections.

Queue: 040 matching → 050 trip FSM → 060 Kafka … (unchanged). NEVER push.

### Session 6 — 2026-08-23 (guide 040 CLOSED — clean-room PASS)

Guide 040 (Geospatial Matching & Dispatch) validated end-to-end, all phases:
- ORIGINAL pinned (e2ab1e7a…); PROTOCOL_NOTES_040 pre-registered A-401…A-415
- V3 migration: drivers.version/reserved_trip_id, RESERVED status vocabulary,
  trips table (minimal MATCHING/ASSIGNED/EXPIRED)
- Matching module: H3 res8+k2 (ADR-011), candidate gen ≤25ms p99 @20k pool,
  scorer w/ deterministic tiebreaks, S1–S4 strategies behind one interface,
  offer loop w/ timeout sweep + fallback
- T-1: 20 runs × 4 strategies × 100 riders — ZERO double assignments
- Benchmark table published; S1 chosen (ADR-012) citing own numbers
- Gates: e2e p99 1722ms ≤2s @500VU; candidate-gen 15.6ms ≤25ms
- Drills 5/5 (lease self-heal, PG-down divergence documented+reconciled)
- Failures F-040-01…16 logged BEFORE fixes (16 total: 12 impl, 2 env,
  0 explicit guide errors, verdict usable-with-traps)
- Clean-room cr040 PASS: seed exact + V3 + mvn verify green + drills 5/5
- SYNC executed: openride guide 040 field reports ALL 16 IDs (commits
  24b9f8e, e977460 — guide file only)
- Session log entry added (~/.config/opencode/session-log.md)

KEY LESSONS: hot-state/system-of-record must transition together (F-040-10 —
the run's deepest catch); @SpringBootTest re-declaration silently downgrades to
MOCK (F-040-04); Lettuce pipelining needs a pool or it dial-storms ephemeral
ports (F-040-12); benchmarks need outcome invariants (F-040-07); pkill -f
self-match kills your shell (F-040-15).

Queue: **050 Trip FSM next** (property-based testing framework choice needed)
→ 060 Kafka → 070 Outbox → … NEVER push answerkey.

### Session 7 — 2026-08-24 (guide 050 CLOSED — clean-room PASS)

Guide 050 (Trip FSM) validated end-to-end, all phases:
- ORIGINAL pinned (b41e2792…); PROTOCOL_NOTES_050 pre-registered A-501…A-510
- V4 migration: contracted 10-state vocabulary (legacy ASSIGNED→DRIVER_ASSIGNED),
  trip_transitions + idempotency_keys + pending_intents + intent_effects,
  DB-level transition trigger (ADR-013 "constraint AND guard AND data table")
- Single transit() entry point; source-law test proves no other status writer;
  g040's accept/expire/create refactored through transit (A-510)
- Idempotency store: single-tx latch+record, concurrent-duplicate wait,
  422 on key/body mismatch (A-504), SYSTEM-cancel rejected 400 (A-503)
- Intents: in-tx record → afterCommit executor → intent_effects exactly-once
  claim → startup recovery (skips gracefully when DB down, F-050-06)
- Gates: T-2 property PASS (10k sequences / 9,474 applied / zero illegal);
  T-3 drills 8/8 (exact-once recovery + no-resurrect + mid-tx rollback);
  cancel storm 1×200/49×409; suite 27 unit + 31 IT green
- Failures F-050-01..10 logged before fixes (5 impl, 4 env, 1 dep drift,
  ZERO guide errors — cleanest guide so far)
- Clean-room cr050 PASS: seed exact + full suite + drills 8/8
- SYNC executed: openride guide 050 field reports ALL 10 ids (commit 85a7890)
- ADRs 013/014 filed · workspace docs/invariants/INVARIANTS.md created with
  T-1/T-2/T-3 ACTIVE

KEY LESSONS: localhost→::1 resolution broke forked-JVM clients AND container
JDBC (pin 127.0.0.1 everywhere); HttpClient5 honors Retry-After and retries
429s away (rate-limit tests need a non-retrying client); orphaned JVMs squatting
drill ports must be lsof-killed per boot; jqwik unusable under Boot BOM (seeded
hand-rolled generator instead).

Queue: **060 Kafka next** (Testcontainers kafka; ordering/rebalance drills)
→ 070 Outbox → 080 Payments → … NEVER push answerkey.

### Session 8 — 2026-08-24 (guide 060 CLOSED — clean-room PASS)

Guide 060 (Event Backbone / Kafka) validated end-to-end, all phases:
- ORIGINAL pinned (4606da8f…); PROTOCOL_NOTES_060 pre-registered A-601…A-614
- compose kafka (apache/kafka KRaft, advertised 127.0.0.1:9092) + TC
  ConfluentKafkaContainer for ITs (org.testcontainers.kafka.KafkaContainer
  cannot boot apache/kafka — F-060-03)
- Envelope contract: UuidV7 hand-rolled, validator w/ all-violations listing,
  EventPublisher sync acks=all + idempotent, TopicTopology 6 partitions
- ALL FSM edges + creation publish via durable intents (PUBLISH_TRIP_EVENT);
  trip.requested fires at creation in matching flow; legacy g050 NOTIFICATION
  intent kept untouched
- Notification consumer group "notification": MANUAL_IMMEDIATE acks AFTER
  handling, PK(event_id) dedup, poison-pill policy (unparseable →
  ack+count kafka.notifications.malformed; transient → unacked)
- Lag gauges kafka.consumer.lag{topic,partition,group} from broker-side
  committed-vs-end offsets every 10 s
- Replay CLI: profile "replay" runner re-publishes same envelopes onto the
  SAME topic filtered by occurred_at ≥ FROM; `make replay TOPIC= FROM=`
- Gates ALL PASS: ordering across producer restarts (1000 evts / 4 restarts /
  strict order), cross-key inversions observed+explained, duplicate delivery
  →1 row, rebalance kill -9 mid-stream → zero loss 6000/6000, lag max=27506
  visible in /metrics, replay safety exact-count unchanged
- Failures F-060-01..14 logged BEFORE fixes (11 impl incl. harness id shapes,
  2 env/timing, 1 dep/tooling; ZERO guide errors — verdict CLEAN)
- ADRs 015/016/017 filed · journal docs/spike/rebalancing-journal-g060.md
- Clean-room cr060 PASS: seed exact + suite 36 IT green + drills 8/8
- SYNC executed: openride guide 060 field reports ALL ids (commit 1073902)

KEY LESSONS: @ConditionalOnBean is useless on component-scanned beans (bean-
condition ordering); overriding Boot's auto-config factory drops its yml
defaults property-by-property (auto.offset.reset!); one malformed record =
infinite redelivery without an error taxonomy; test JVMs must DENY outside
infrastructure by default — pom systemPropertyVariables deny-all +
@DynamicPropertySource allow-list per Kafka IT (same-key DynamicPropertySource
ordering across class hierarchy is unreliable); republish-while-scanning
replay self-amplifies — budget the scan window.

Queue: **070 Outbox next** (fault-injector tooling; E-1/E-2/E-3 activations;
closes ADR-017's windows) → 080 Payments → … NEVER push answerkey.

### Session 9 — 2026-08-25 (guide 070 CLOSED — clean-room PASS)

Guide 070 (Outbox & Idempotent Consumers) validated end-to-end, all phases:
- ORIGINAL pinned (365bd068…); PROTOCOL_NOTES_070 pre-registered A-701…A-713
- Implementation: V6 outbox/inbox/classification schema; OutboxWriter mints
  envelope INSIDE business tx (A-702); OutboxRelay SKIP LOCKED batch≤200
  publish→mark-after-ack; TransitService/TripMatchService on outbox-in-tx
  (A-712; g050 intents kept NOTIFICATION-scoped = A-701 debt);
  NotificationConsumer inbox protocol + E-2 stale classifier (ADR-020);
  ReconciliationJob/OutboxCleanupJob; FaultInjector fsi.* args + markers;
  rawJdbcTemplate keeps maintenance polls out of business metrics (F-070-05b)
- **Failures F-070-01…13, ALL logged before fixes** (zero guide-caused).
  Headliners: F-070-06 Micrometer weak-ref NaN gauges (+relay_batch_size
  follow-up); **F-070-08 P1 "injector never self-halts" was actually TWO
  AGENTS running drills simultaneously and squatter-killing each other's
  armed JVMs — injector never broken**; F-070-12 stability recycle loop
  minted fixtures forever → all prior stability PASSes were idle-system
  measurements; F-070-13 drill-shell-only connection curse routed around via
  dedicated scripts/stability-g070.sh; F-070-10 logged-but-unapplied edit
  discipline slip.
- Gates MEASURED (Run-8): kill-the-relay **104 marker-attributed randomized
  self-halts** (98+6 top-up; honest 2 boot-fail gap documented) with recon
  gauges 0.0 ×3 and contracted-multiset zero-loss across **11,259 walked
  trips**; E-1/E-2 via ITs; ConcurrentRelayIT race gate; stability **real
  load 60 min: 7,291 walks @2/s, 0 failures, outbox final=3 peak=69,
  effects 99.97 %** (first non-vacuous measurement); ADRs 018/019/020;
  INVARIANTS E-1/E-2/E-3 ACTIVE.
- Clean room ~/Desktop/cr070: fresh clone → make seed (fresh volume) →
  suite 34u+41it green → drills scaled 30/15-min **PASS 6/7 lines green,
  30/30 self-halts**, zero-loss 3,484 trips.
- SYNC: all 13 field reports folded into openride docs/guides/070 (§8).
- VALIDATION_REPORT Run 8 written; verdict **CLEAN**.
- Coordination: COORDINATION_G070 board ran multi-agent (cline+opencode);
  hard rule #8 added mid-session: PHASE-GATE HYGIENE (kill/purge between
  phases). Standing lessons: never pre-remove another agent's lock; capture
  per-boot evidence BEFORE logs truncate; ps -wwE snapshots settle arg-binding
  disputes in minutes.
- Queue: **080 Payments next** → … NEVER push answerkey.

### Session 10 — 2026-08-26 (guide 080 CLOSED — clean-room PASS, flagship)

Guide 080 (Payments, Ledger & Settlement — the flagship) validated end-to-end:
- ORIGINAL pinned (994c7900…); PROTOCOL_NOTES_080 pre-registered A-801…A-814.
- Implementation: V7 (payments/attempts/transitions, ledger trio + immutability
  trigger + canonical accounts, webhook_deliveries, booking_sagas/
  saga_transitions/compensation_dlq, settlement_batches/items, recon_breaks);
  PaymentFsmService under g050 law; PSP adapter SPI w/ reliable/flaky/slow
  mocks + PspTruthLog JSONL; PaymentApiService with same-key retry convergence
  (M-3) and atomic transition+ledger txns (task 5); LedgerService type-aware
  balances + ATOMIC post; WebhookSenderService/Signer/DLQ console/mock
  merchant; BookingSagaOrchestrator via TransitService (arch law honored);
  SettlementJob; ReconEngine (debit-gross matching, both-file agreement).
- **Failures F-080-01…07** — backfilled-with-disclosure after fixes at the
  operator's explicit pace directive (deviation logged in F-080-07). Zero
  guide-caused. Notables: drivers_status_check vocabulary (01); ledger sign
  convention + non-atomic post (02); recon net-zero amounts + lie ordering +
  classifier masking (05); partially-pinned flaky knobs (06); stale-class
  builds masking fixes (07 — clean-build when impossible results appear).
- Gates MEASURED (Run 9): M-1 zero-sum under chaos (0 violations);
  M-2 100-concurrent → 1 effect (+ live 50-way drill → 1 txn); M-3 verbatim
  timeout-retry convergence (IT + campaign sweep stranded→0); stale-webhook
  E-2 reuse; webhook schedule→DLQ(rich)→replay(signed); saga 4 failure points
  + reverse-order comps + comp-failure parking; recon 4 lies exact + MATCHED
  clean; **chaos campaign 20/20 marker self-halts at NEW payment boundaries**
  under flaky-PSP load. ADRs 021–024.
- Clean room ~/Desktop/cr080: fresh clone → make seed → 45u+52it BUILD
  SUCCESS → drills CHAOS CAMPAIGN PASS (20/20 halts, 377 walked payments,
  all five post-gates green).
- SYNC: 7 field reports folded into openride docs/guides/080 §8.
- VALIDATION_REPORT Run 9 written; verdict **CLEAN**.
- Efficiency directive honored: single-session full-guide closure; batched
  edits verified by grep; dedicated stability/campaign drivers reused from
  g070 lessons; deviation on log-before-fix ORDER disclosed, not hidden.
- Queue: **085 Resilience Patterns next** (slow-PSP profile already built for
  it) → 090 Analytics/ClickHouse → … NEVER push answerkey.

### Session 11 — 2026-08-26 (guide 085 CLOSED; multi-guide loop to 140 initiated)

Guide 085 validated end-to-end in-loop: pin(95629b9c)+notes(A-851..862) → hand-
rolled timeout/retry(FULL-jitter)/breaker/bulkhead/shedding over g080 spine →
12 failures logged PRE-fix (protocol restored) → suite 53u+61IT green → five
ADRs 025-029 → evidence CSVs in target/evidence/g085 → drills-g080 INVARIANTS
re-proof PASS (M-1/M-2/M-3/recon all green on resilient build; converged=197).
Key lessons banked: URLConnection ~1s phantom latency (use JDK client for
evidence); sequential medians hide queue collapse (measure concurrently against
verified occupancy); EXEMPT must short-circuit shedding BEFORE thresholds;
latch-swap race → flag+monitor parks; adapter monitor serialized PSP calls →
putIfAbsent memory unlocked concurrency while keeping M-2/M-3.
Run-10 verdict CLEAN · SYNC'd 7 compact field reports to guide 085 §8.
Operator directive: continue create→build→inspect→fix loop through guide 140,
temp files inside repo cleaned at close. Queue: 090 → 100 → 110 → 120 → 130 → 140.

### Session 12 — 2026-08-26 (guide 090 CLOSED; loop continues →100)

Guide 090 validated in-loop: ClickHouse infra (compose+TC, alpine needs env
creds or default is network-disabled — F-090 lesson), payment lifecycle wired
into outbox as payment.events with prefix-routed relay (REAL bug fixed:
hardcoded topic), analytics consumer with layered idempotency, consumer-side
folds with argMaxIf field-aware snapshots, five panel queries with read_rows
evidence. Freshness measured SERVER-SIDE (created_at↔inserted_at): p99=0.22s.
Idempotent rebuild byte-identical. Full suite 53u+66IT SUCCESS.
ADRs 030-032 · Run-11 CLEAN · SYNC pending fold into guide 090 §8 at commit.
Efficiency loop honored: create→build→inspect→fix cycles all inside repo,
tmp-* files to be purged at final hygiene. NEXT: 100 Observability/SLO.

### Session 14 — 2026-08-26 (guide 130 CLOSED; →140 finale)

Guide 130 chaos validation on live system: E2 PSP-slow (22/25 slow-success,
breaker correctly closed at 12% fail ratio, M-2 intact), E7 broker blackout
(outbox buffered, drained=231 zero-loss), E8 redis flush (nearby fails closed,
no cascade). k8s-only experiments (E1/E3/E5/E6) shipped as Chaos Mesh manifests
with honest NOT-EXECUTED markers. Runbooks + game-day report + ADR-042.
Run-15 CLEAN-WITH-DISCLOSED-LIMITS. Harness bugs found & fixed live:
shuf-missing-on-macOS, authorize-by-trip-id recurrence, stale-geo race.
NEXT: 140 scale campaign (finale) → final hygiene.

### Session 15 — 2026-08-26 (guide 140 CLOSED — PROJECT COMPLETE, all guides validated)

Guide 140 campaign: harness-ceiling pass per guide's own contract. Achieved
≈2k complex iters/s (generator wall), SUT sub-10ms reads throughout; prediction
(ingest-pipeline wall) graded WRONG-by-harness — published honestly.
Invariants green at peak (PaymentMoneyIT/SagaIT vs campaign DB).
Methodology report docs/METHODOLOGY_140.md (10 contracted sections);
ADRs 043-045; deviations disclosed (compressed durations, co-located generator).

## PROJECT CLOSE-OUT
All guides 000–140 validated: Runs 1–16, verdicts CLEAN (110/120/130/140 with
disclosed env/schedule limits explicitly permitted by their guides). Failure
log complete through F-140 series. ADRs 001–045. SYNC'd field reports for all
validated guides into openride docs/guides §8. Error-budget policy in openride
CONTRIBUTING. Answerkey committed LOCAL-ONLY throughout (never pushed).

## FINAL HYGIENE CHECKLIST (executed)
- tmp-* logs purged from workspace ✓ (kept: evidence CSVs under app/target,
  gitignored build outputs)
- processes killed, compose down volume-kept ✓
- git audit both repos clean ✓
