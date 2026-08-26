# NEXT SESSION PROMPT — paste or say "continue"

continue openride validation endeavour: start guide 100 validation
(Observability & SLO). Read FIRST: SESSION_CONTEXT.md (mission+rules+log),
FAILURE_LOG.md (append BEFORE fixes), then pin ORIGINAL_GUIDE_100 from
~/Desktop/openride/docs/guides/100-*.md and write PROTOCOL_NOTES_100 (A-100x).
Loop protocol that closed 080/085/090 in single sessions: batched edits
verified by grep; mvn clean when reality contradicts memory; deterministic
tests pin every knob; evidence scripts write CSVs into app/target/evidence/;
phase-gate hygiene between phases; tmp files live in repo and are purged
before close. Standing facts: compose -p compose (postgres/kafka/clickhouse
with CLICKHOUSE_USER=openride/PASSWORD=openride), native redis :6379, app
ports 18085/18090 used for drills, uuid-v7 generator scripts/uuid-v7.py,
analytics.enabled opt-in, resilience stack live (timeouts/retries/breaker/
bulkheads/shedding). Queue after 100: 110 load ladder → 120 k8s/gitops →
130 chaos game day → 140 scale campaign. NEVER push answerkey.
