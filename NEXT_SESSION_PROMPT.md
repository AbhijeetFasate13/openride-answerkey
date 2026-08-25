# NEXT SESSION PROMPT — paste or say "continue" (agent: read this first)

continue openride validation endeavour: start guide 080 validation.
Read FIRST (in this order, no further exploration needed):
1. ~/Desktop/openride-answerkey/SESSION_CONTEXT.md   — mission, rules, session log
   (guides 000–070 CLOSED; clean-room PASS each; report Runs 1–8 written;
   INVARIANTS A-…E ACTIVE; queue: 080 Payments → later guides)
2. ~/Desktop/openride-answerkey/FAILURE_LOG.md        — append F-080-01+ BEFORE fixes
3. ~/Desktop/openride-answerkey/ORIGINAL_GUIDE_080.md + write PROTOCOL_NOTES_080.md
   pre-registering ambiguities (A-801…) BEFORE implementing
4. COORDINATION file pattern: if a second agent joins, create
   COORDINATION_G080.md with the claim board + hard rules incl. #8
   PHASE-GATE HYGIENE and the F-070-08 lesson (one heavy-op owner at a time;
   never run two boot/kill loops against shared ports).

Standing environment facts (do NOT rediscover):
- compose -p compose: postgres :5432, kafka :9092; native redis :6379.
  Pin 127.0.0.1 everywhere. `make seed` = canonical fresh DB + contracted volumes.
- macOS bash 3.2: no mapfile; zsh tool-shell doesn't word-split $VAR — use bash
  for anything using $PSQL-style vars.
- set -euo pipefail traps: grep-on-empty kills pipelines (|| true); functions
  ending in failing `[ ] && …` return non-zero under set -e (end with return 0).
- Micrometer gauges: NEVER registry.gauge(name, new AtomicLong()) inline —
  strong-ref map + .set() (F-070-06 class).
- Drill harnesses: marker-attributed deaths (F-070-08c), lock with owner-pid +
  stale-steal (F-070-09a), survivor forensics, stability needs PROVEN real load
  (F-070-12) via dedicated driver if the main shell misbehaves (F-070-13).
- Test isolation defaults in pom (dead broker + events.publish-enabled=false);
  Kafka/outbox ITs override explicitly.

Phase order per protocol: pin → notes → implement → log-failures-first →
annotated-incrementally → verify → measure gates → clean-room cr080 → Run-9 →
SYNC field reports → SESSION_CONTEXT block → session-log → NEXT_SESSION_PROMPT
(090) → final local commit + hygiene. NEVER push answerkey. NEVER edit pinned
originals.
