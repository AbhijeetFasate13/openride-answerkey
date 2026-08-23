# NEXT SESSION PROMPT — paste or say "continue" (agent: read this first)

continue openride validation endeavour: start guide 060 validation.
Read FIRST (in this order, no further exploration needed):
1. ~/Desktop/openride-answerkey/SESSION_CONTEXT.md   — mission, rules, session log
   (guides 000–050 CLOSED; clean-room PASS; report Runs 1–6 written)
2. ~/Desktop/openride-answerkey/FAILURE_LOG.md       — append-only, source of truth
   (skim F-050-* section; environment lessons carry over)
3. ~/Desktop/openride/AGENTS.md "Validation-hint protocol" + rules:
   SYNC POLICY after every guide closes (field reports = one ### entry per
   FAILURE_LOG id, ALL ids, symptom-titled headlines, tiered <details> hints,
   last-resort = exact answer-key path); openride touched ONLY via guide
   field-report appends; two repos, local commits only, NEVER push answerkey.
Setup before implementing (same as every run):
4. cp ~/Desktop/openride/docs/guides/060-*.md ~/Desktop/openride-answerkey/ORIGINAL_GUIDE_060.md
   (+ sha256 file). Write PROTOCOL_NOTES_060.md BEFORE implementing,
   pre-registering ambiguities A-6xx. Create ANNOTATED_GUIDE_060.md and update
   it INCREMENTALLY as roadblocks hit — never retrofitted.
5. Log EVERY failure to FAILURE_LOG.md BEFORE fixing (append-only).
Standing environment facts (do NOT rediscover):
- Native redis-server shadows compose on :6379 (F-030-03): app+tests target
  localhost:6379 = NATIVE instance. Compose Postgres :5432 unaffected.
  NOTE end-of-day hygiene: compose containers were `make down`-ed; volume
  compose_pgdata RETAINED — dev DB still at seed + V4 schema; just `make up`.
- COMPOSE_PROJECT_NAME pinned in Makefile (-p compose); unset hostile env vars.
- Tomcat maxConnections=20000; PEXPIRE is milliseconds.
- JDK 25 / Boot 3.5.4 / k6 v2.2.0 installed. Dev DB at contracted seed state
  (10k users / 2k drivers / 3k vehicles / 50k trip_requests) + V4 FSM schema.
Carried lessons — do NOT repeat these classes of mistakes (details in FAILURE_LOG):
- pkill -f with a pattern that appears in your own command kills your shell →
  pidfiles ($! > /tmp/x.pid); drill boots must lsof-kill port squatters.
- Log failure → then fix → then verify; never rewrite history.
- @SpringBootTest re-declared on a subclass defaults webEnvironment to MOCK —
  declare RANDOM_PORT explicitly (or NONE if no HTTP needed).
- Pin 127.0.0.1 everywhere: macOS currently resolves localhost ::1-first which
  breaks forked-JVM clients AND Testcontainers JDBC (F-050-02).
- Rate-limit tests need a NON-retrying client: Apache HttpClient5 honors
  Retry-After and retries 429s away (F-050-10). Burst assertions must be
  pace-independent (F-050-09).
- jqwik is unusable under Boot 3.5.4 BOM (F-050-04) — seeded hand-rolled
  generators for property gates.
- Hot state and Postgres are two stores; transitions must write BOTH consistently.
- Benchmarks/outcome drills need invariant checks or they publish nonsense.
Discipline:
- Token efficiency: grep/sed targeted reads; batch shell commands; don't re-read
  files read this session.
- Skills: systematic-debugging before proposing fixes; verification-before-
  completion before claiming any gate passes.
- After guide 060 fully closes (all gates measured + clean-room PASS in
  ~/Desktop/cr060): execute SYNC POLICY into openride immediately, append Run-7
  to VALIDATION_REPORT.md, add SESSION_CONTEXT session block, insert entry
  (newest-first) into ~/.config/opencode/session-log.md. NEVER push answerkey.
End-of-day hygiene (already done last session): temp files purged, compose down
(volume kept), no stray JVMs. Redo before closing.
This prompt front-loads only durable knowledge, points to files instead of
pasting them, and encodes the failure patterns of runs 1–6 so the next agent
starts where I ended — not where I started.
