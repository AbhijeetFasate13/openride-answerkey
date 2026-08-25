# NEXT SESSION PROMPT — paste or say "continue" (agent: read this first)

continue openride validation endeavour: start guide 085 validation
(Resilience Patterns — the slow-PSP mock from 080 is your load generator).
Read FIRST (in this order, no further exploration needed):
1. ~/Desktop/openride-answerkey/SESSION_CONTEXT.md   — mission, rules, session log
   (guides 000–080 CLOSED incl. flagship; report Runs 1–9; queue:
   085 Resilience → 090 Analytics/ClickHouse → 100 Observability → …)
2. ~/Desktop/openride-answerkey/FAILURE_LOG.md        — append F-085-01+ BEFORE fixes
3. ~/Desktop/openride-answerkey/ORIGINAL_GUIDE_085.md (copy+pin from
   ~/Desktop/openride/docs/guides/085-resilience-patterns.md first) + write
   PROTOCOL_NOTES_085.md pre-registering ambiguities (A-851…) before code.
4. Single-agent pace protocol that closed 080 in one session:
   batched edits VERIFIED by grep after each batch; mvn clean when results
   look impossible (stale classes lie); deterministic tests pin EVERY flaky
   knob; dedicated drivers for long phases (scripts/stability-g070.sh,
   scripts/drills-g080.sh patterns); phase-gate hygiene between phases.

Standing environment facts (do NOT rediscover):
- compose -p compose: postgres :5432, kafka :9092; native redis :6379.
  Pin 127.0.0.1 everywhere. `make seed` = canonical fresh DB + volumes.
- zsh tool-shell doesn't word-split $VAR and aborts on unmatched globs —
  run $PSQL-style pipelines under bash; quote rm paths defensively.
- Micrometer gauges: strong-ref map + .set() only (F-070-06).
- Drivers table vocabulary: OFFLINE/AVAILABLE/ON_TRIP/RESERVED (V3) — no ASSIGNED.
- Trip status writes ONLY via TransitService (arch law test enforces).
- PSP mocks: psp.mock.profile reliable|flaky|slow; slow = 2–30 s latency,
  BUILT FOR 085 — resilience drills should drive it with timeouts/circuit-
  breakers/bulkheads rather than new mocks.
- Test isolation defaults in pom; Kafka ITs override explicitly.

Phase order per protocol: pin → notes → implement → log-failures-first (IN
ORDER this time) → annotated-incrementally → verify → measure gates →
clean-room cr085 → Run-10 → SYNC field reports → SESSION_CONTEXT block →
session-log → NEXT_SESSION_PROMPT (090) → final local commit + hygiene.
NEVER push answerkey. NEVER edit pinned originals.
