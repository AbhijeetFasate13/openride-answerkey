# VALIDATION_REPORT — Guide 000 (Setup & Environment)

Date: 2026-08-22 · Validator: AI agent, following the 11-phase validation protocol
Original guide: `ORIGINAL_GUIDE.md` (SHA256 verified unchanged post-validation —
see `ORIGINAL_GUIDE.sha256`)

---

## Executive summary

**Yes — Guide 000 successfully leads a competent developer to the intended project,
but not without avoidable friction.** All nine objectively testable claims were
implemented and verified, all acceptance gates pass (including failure drill #1 and
real-SIGTERM graceful shutdown), and the result reproduces from a clean clone.
However, **3 of 6 recorded failures are caused by the guide itself**, one of which
(`make test` at Stage 0) makes a mandated gate literally unachievable as written and
would cost every new learner real time. With `ANNOTATED_GUIDE.md` in hand, a learner
should complete this stage smoothly; with only the original guide, they will get
stuck twice through no fault of their own.

## Guide quality

**Correct & effective sections**
- §3 environment contract + provided `make verify-env` — worked first try
- §3 dev-dependencies contract — compose stack healthy exactly as specified
- `/healthz` `/readyz` behavioral contract — implemented precisely; liveness/readiness
  split proven under outage
- Graceful-shutdown contract (incl. <30s bound) — met with margin (4–5s measured)
- Failure drill #1 — well-designed; recovery-without-restart genuinely observable
- Data lifecycle (`down` preserves / `nuke` destroys) — verified

**Incorrect sections**
1. Task 8 + gate: `make test` requires a root pom that Stage 0 deliberately lacks
   (**F-001**, guide error) — blocks CI gate identically
2. Acceptance gate "`make up --wait`" — invalid make syntax (**F-005**)

**Ambiguous sections**
3. JSON-log check implies curl→log-line causality that default Boot doesn't have
   (**F-002**) — also invites piping the HTTP response into jq (a trap I fell into)
4. `/readyz` non-200 code unspecified (learner choice; validation chose 503)
5. Actuator listed as starter while contract paths are custom endpoints (choice made:
   hand-rolled controllers)
6. Slow-endpoint path unspecified (choice: `POST /dev/sleep?ms=…`)
7. DB connection config for the app never stated anywhere (choice: defaults mirroring
   compose contract)

**Missing steps**
8. No instruction for how integration tests are wired into `verify` — combined with
   Surefire/Failsafe naming conventions this produced a *silent false-green* (**F-004**,
   half implementation mistake, half missing instruction)

**Fragile assumptions**
9. Task 8 assumes a git remote + GitHub Actions availability without stating them

**Environment-dependent instructions**
10. Structured-logging mechanism differs across Boot versions (<3.4 needs an encoder;
    ≥3.4 native). Validation used Boot 3.5.4 on JDK 25 LTS — permitted by the "21 or
    later LTS" contract; note that "Spring Boot 3.3+" from an earlier draft would
    have been tight on JDK 25.

## Failure statistics

| Category | Count | IDs |
|---|---|---|
| Total failures | **6** | F-001…F-006 |
| Guide-caused | **3** | F-001, F-002, F-005 |
| Implementation mistakes (guide correct) | 2 | F-003, F-004* |
| Missing instruction (shared blame) | 1 | F-004* |
| Intentional deviation / environment constraint | 1 | F-006 |
| Dependency/version drift | 0 | — |
| Security issues | 0 | — |

\* F-004 is jointly classified per protocol rule 14.

## Critical failures (would block or mislead a fresh developer)

1. **F-001 — `make test`/CI impossible before root pom exists.** Every learner hits
   it; error message is clear but the fix contradicts guide sequencing (root pom is
   "introduced" in guide 010).
2. **F-004 — silent test skip.** A learner naming IT classes conventionally gets
   BUILD SUCCESS with zero integration tests executed. False confidence is worse than
   an error.
3. **F-002 — unverifiable log gate.** The stated check can never pass as written;
   learners may waste time debugging jq instead of noticing no line is emitted.

## Corrected knowledge (what ANNOTATED_GUIDE adds over ORIGINAL)

- Root aggregator pom needed at Stage 0; why reactor ≠ parentage
- One INFO log line required to make the JSON gate deterministic; jq runs on *log
  lines*, never response bodies
- Failsafe must be bound for `*IT`; always cross-check authored-vs-executed test counts
- readyz → 503 rationale; DB coordinates contract mirrored from compose
- `make up --wait` wording trap; container names are project-prefixed
- Structured logging is one YAML property on Boot ≥3.4
- Local-only alternative for the "push + green CI" step when no remote exists

## Reference implementation status

Location: `workspace/` (committed; clean-room clone re-verified everything below).

Implemented & tested:
- Spring Boot 3.5.4 app (Java release 21): `/healthz`, `/readyz` (JDBC probe,
  2s query timeout, Hikari conn-timeout 2s), `POST /dev/sleep?ms=` bounded 0–30s
- Native structured logging (`logstash` console format)
- Graceful shutdown (`server.shutdown=graceful`, 30s lifecycle phase)
- Config via env-overridable defaults matching compose contract
- Tests (8 total, all passing): readiness unit ×3 (mock JdbcTemplate up/down/null);
  degraded-context ×2 (dead URL ⇒ readyz 503, healthz still 200);
  `HealthEndpointIT` ×2 (Testcontainers Postgres: readyz tracks container
  stop/start lifecycle); `GracefulShutdownIT` ×1 (in-flight request completes
  during close; close <30s)
- Gate runner `scripts/verify-stage0.sh` automating §5 incl. failure drill #1
  (measured: 503 during outage, healthz unaffected, ~6s recovery w/o restart),
  SIGTERM drill (200 completed, exit 4s), data lifecycle checks — ALL PASS
- Clean-room: fresh clone + wiped volumes → verify-env ✓, make up ✓, mvn verify
  8/8 ✓, gate script ALL PASS

## Remaining limitations (explicitly NOT claimed)

1. **Remote CI unverified** — repo intentionally has no remote (user constraint);
   workflow YAML parses and its exact command passes locally, but runner-image
   behavior on github.com remains untested.
2. **Clean room used warm ~/.m2** — dependencies weren't re-fetched from Central;
   a fully cold cache run was skipped (time/risk tradeoff). Risk assessed low
   (all artifacts pinned by parent BOM).
3. **JDK 25 vs 21** — contract permits ≥21 LTS; behavior on exactly JDK 21 not
   separately exercised (no API above 21 used).
4. **Scope** — this validates Guide 000 ONLY. Guides 010–140 remain unvalidated;
   queued in SESSION_CONTEXT.md with method notes.
5. Production-readiness: Stage 0 explicitly excludes auth, metrics exposure beyond
   defaults, migrations, TLS — nothing here is production-anything yet, by design.
   No production-readiness claim is made.

## Verdict

Guide 000: **usable, with two pre-seeded traps worth defusing via the annotated
version.** Recommended guide edits (for the maintainer's own pass): fix task 8/gate
sequencing (root pom), rewrite the JSON-log check, fix `make up --wait`, add one
sentence on test wiring, state the DB config expectation.

---

# Validation Run 2 — Guide 010 (Modular Monolith Foundations)

Date: 2026-08-23 · Original: ORIGINAL_GUIDE_010.md (SHA256-pinned, unchanged)

## Executive summary

**The guide's contracts are buildable and its gates are meaningful — the load gate
even caught a real flaw in the guide's own schema.** All nine objectively-testable
claims verified; 19 tests green; clean-room clone passed end-to-end. But validation
surfaced **2 guide errors, 1 guide design flaw, and a systematically reproducible
migration deadlock** that would each cost a learner hours.

## Findings summary (full detail in FAILURE_LOG F-010-01…08)

| ID | Class | Essence |
|---|---|---|
| F-010-01 | Missing instruction | Enabling Flyway breaks Guide-000's DB-less tests; no compat note given |
| F-010-02 | **Guide error** | Contract mandates CITEXT; extension creation never instructed (`42704`) |
| F-010-03 | Impl mistake (mine) | TC container restart remaps ports — recovery assert moved to stable-port drill |
| F-010-04 | Impl mistake (mine) | Epoch-millis cursor tokens truncate microseconds → empty pages on bulk data |
| F-010-05 | Guide gap | Migrations meet dirty dev DBs: `baselineOnMigrate` dilemma unstated |
| F-010-06 | **Guide design flaw** | Contracted indexes cannot serve contracted list endpoint: seq-scan+heapsort over ~80k rows at 400/s → med 296ms; fixed by V2 `(requested_at DESC,id DESC)` → p99 **1.23ms** |
| F-010-07→08 | Design problem + ops lesson | `CREATE INDEX CONCURRENTLY` inside boot-time Flyway deadlocks against Flyway's own validate connection — reproduced TWICE on fresh DBs; plus orphaned-JVM advisory-lock queue recovery |

## Failure statistics

Total 8 · guide-caused 4 (F-01,F-02,F-05,F-06) · impl mistakes 2 (F-03,F-04) ·
systematic design+ops 2 (F-07/08) · security issues 0

## Critical for new developers

1. F-010-02 (CITEXT) — hard stop at task 1
2. F-010-06 (missing sort index) — gate unachievable without schema change
3. F-010-08 (CIC deadlock) — mysterious multi-minute hangs with misleading symptoms

## Evidence highlights

- Load iteration table incl. failed hypotheses: docs/loadtest/BASELINE.md
- Index labs (0.022ms vs 6.7ms; 0.096ms vs 1.748ms): docs/index-lab/
- Concurrency gate: 20 rounds × double-cancel → exactly one winner, deterministic
- Deep-page: 10ms first page → 1ms at depth ~1000 (keyset flatness proven)
- Drill: 113 committed / 9 outage-failures / ~15s recovery / integrity clean
- Clean-room: fresh clone → test suite green → seed → drill ALL PASS

## Remaining limitations

1. Remote CI still unverifiable (no-push constraint)
2. Clean room shares warm ~/.m2 (cold-cache fetch not exercised)
3. Load co-location (generator+SUT one laptop) — absolute numbers are machine-
   relative; the *iteration deltas* carry the signal
4. Guides 020–140 remain queued (SESSION_CONTEXT.md)

---

# Validation Run 3 — Guide 020 (Caching & Rate Limiting)

Date: 2026-08-23 · Original: ORIGINAL_GUIDE_020.md (SHA256-pinned, unchanged)

## Executive summary

**All seven contracted behaviors implemented and every acceptance gate measured
PASSING — including the stampede gate, the two-replica shared-budget drill, and all
three §3 non-functional gates with wide margins.** Redis cache-aside (user 300s±10%,
driver 120s, negative driver 60s), single-flight, Lua token-bucket limiter with
contracted headers: p99 0.99ms cached reads (gate ≤10ms), hit ratio 99.96% under the
contracted skewed mix (gate ≥90%), limiter overhead ≈0ms p99 (gate ≤3ms). Unlike runs
1–2, validation surfaced **no guide errors** — all six failures were implementer or
environment issues, two of them a recurring "submission count ≠ concurrency" harness
mistake class worth teaching explicitly.

## Findings summary (full detail in FAILURE_LOG F-020-01…06)

| ID | Class | Essence |
|---|---|---|
| F-020-01 | Impl mistake (+withdrawn misdiagnosis) | Wrong `@Primary` import blamed on corrupted jar; checksums proved artifact authentic before any purge |
| F-020-02 | Impl mistake | SingleFlight leader swallowed its own loader exception → returned null while waiters errored correctly |
| F-020-03 | Impl mistake in harness (guide silent) | Stampede gate conflated submission count with concurrency; ~1ms loader lets arrivals outlive the flight → deterministic loader-delay seam added |
| F-020-04 | Impl mistake ×2 | Mixed-type Lua reply (`number` vs `tostring`) made limiter reject 100%; filter hardcoded X-RateLimit-Limit |
| F-020-05 | Impl mistake in harness | Sequential drill curls (~15/s) fired below refill (25/s) → bucket never emptied; parallel firing fixed |
| F-020-06 | Environment/tooling | Exported COMPOSE_PROJECT_NAME hijacked later compose commands; Makefile now pins `-p compose` |

Contract quirk A-203 (pre-registered, not a failure): invalidation contract references
mutation paths that don't exist yet (only creates); evict hooks wired at
register/addVehicle, PATCH-case deferred until update endpoints exist.

## Failure statistics

Total 6 · guide-caused **0** · impl mistakes 4 (F-01,F-02,F-03,F-04) · harness
concurrency-class 2 (F-03,F-05) · environment 1 (F-06) · security issues 0

## Critical for new developers

1. F-020-02 — single-flight error propagation: leader vs waiter paths must share one flow
2. F-020-03/05 — "N concurrent requests" gates are untestable without timing control;
   sequential loops ≠ bursts
3. F-020-04 — mixed-type Lua replies silently break every consumer comparison

## Evidence highlights

- Benchmark (contracted mix, universe 1000 / top 5% take 40% @ 500 rps, 45s):
  Run A (limiter off via CLI overrides) p99 **0.99ms**, hit ratio **99.96%**
  (22,496 hit / 8 miss deltas), checks 100%
- Run B (production limiter ON, unique X-Api-Key per VU): p99 **0.72ms** →
  limiter overhead ≈ 0 (gate ≤3ms). docs/loadtest/BASELINE.md
- Stampede IT: expired hot key + 1000 readers → exactly 1 DB load (loader-delay seam)
- Negative cache: repeated bogus-driver 404s → 1 load within TTL
- Two-replica drill `scripts/verify-guide020.sh`: 56 allowed / 104 rejected,
  correct X-RateLimit-* + Retry-After, rejections split 54/50 across replicas
- Suite: 9 IT classes / 15 tests green (`mvn -pl app -am verify`)
- ADRs filed: ADR-006 (cache strategy & TTL policy), ADR-007 (rate-limit algorithm)
- Clean-room (fresh clone ~/Desktop/cr020): make up ✓ → migrate V1+V2 on empty
  schema ✓ → make seed exact contracted counts (10k users / 2k drivers / 3k
  vehicles / 50k trips) ✓ → two-replica drill PASS (57 allowed / 103 rejected,
  429s both replicas) → mvn verify BUILD SUCCESS (11 unit + 15 IT)

## Remaining limitations

1. Remote CI still unverifiable (no-push constraint)
2. Clean room shares warm ~/.m2 (cold-cache fetch not exercised)
3. Single-flight scope is per-JVM (A-206); distributed variant deferred to guide 040
4. Redis-down behavior (A-208): cache falls through to DB, limiter fails-open —
   revisited properly in the resilience stage (085)
5. Guides 030–140 remain queued (SESSION_CONTEXT.md)

## Verdict

Guide 020: **clean — no guide defects found; usable as written.** The forcing problems
are well-chosen and the gates genuinely discriminating (they caught two distinct
harness-mistake classes). Recommended guide edit (minor only): state HOW "1000
concurrent readers" should be made simultaneous when testing single-flight, since the
gate's "exactly 1 load" assertion depends on it.

---

# Validation Run 4 — Guide 030 (Realtime Location)

Date: 2026-08-23 · Original: ORIGINAL_GUIDE_030.md (SHA256-pinned, unchanged)

## Executive summary

**All contracted gates measured PASSING at full contract scale** — 10,000 WS
connections held for 600s at 10k msg/s with zero frame drops, ingest avg ~93µs
(gate ≤100ms p99), nearby keep-alive p99 ~10ms (gate ≤20ms), 30-min soak with
flat heap/fds, and all three failure drills green. The concurrency spike (task 1)
produced the required data artifact before ADR-008. Validation caught **two real
implementation design flaws via the guide's own gates** (TTL unit bug, nearby N+1)
plus a hard platform ceiling (Tomcat maxConnections) — exactly the class of
lesson this guide exists to teach.

## Findings summary (FAILURE_LOG F-030-01…06)

| ID | Class | Essence |
|---|---|---|
| F-030-01 | Impl mistake (harness) | Echo client omitted line terminator → symmetric readLine deadlock on BOTH servers; wire-capture isolated it |
| F-030-02 | Impl mistake | `realtime.ttl-seconds` fed to PEXPIRE (ms!) → pos keys died in 90ms |
| F-030-03 | Environment | Dual Redis split-brain: native redis-server shadows compose on loopback; all probes must target the instance the app actually uses |
| F-030-04 | Impl mistake (test) | Poll asserted wire token ONLINE vs column AVAILABLE — two vocabularies, one seam |
| F-030-05 | Impl gap (calibration) | Hard ceiling at exactly 8192 conns = Tomcat default maxConnections; contract needs 10k |
| F-030-06 | **Design flaw (caught by gate)** | Nearby N+1: ≤50 sequential HGETALLs per request → p99 31.8ms > 20ms gate; pipelined fix |

Failure statistics: total 6 · guide-caused **0** · impl mistakes 5 · environment 1 ·
security issues 0

## Evidence highlights

- Spike artifact: docs/spike/concurrency-spike.md (VT vs Netty, memory/conn + RTT)
- Ladder tables + soak samples: docs/loadtest/g030-rungs/
- Drill transcript: scripts/drills-g030.sh output (isolated redis :6390)
- ADRs 008 (concurrency model w/ own data), 009 (drop policy), 010 (TTL freshness)
- Suite: 20 tests incl. IngestQueue drop-policy unit tests, ack/monotonic IT,
  flip-durability IT (survives FLUSHALL), TTL-mechanism IT, nearby IT

## Remaining limitations

1. Single-machine load: generator co-located with SUT; absolute numbers machine-
   relative (rung DELTAS carry signal)
2. Native dev Redis shadowing compose (F-030-03): functionally consistent but
   "compose = dev stack" is not literally true on this laptop
3. Ack delivery is coalescing-bounded (~1/s/conn) — ack counts ≠ frame counts by
   design; verified against expected ceiling not raw equality
4. Distributed single-flight / multi-node ingest deferred (guide 040+)
5. Guides 040–140 remain queued

## Verdict

Guide 030: **usable as written — zero guide defects found across all phases.**
Its forcing problems are genuinely discriminating (both design flaws were caught
by guide-authored gates, not by review). Recommended minor edit: state that WS
connector limits (e.g., Tomcat maxConnections) are part of task-7 calibration.
