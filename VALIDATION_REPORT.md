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
