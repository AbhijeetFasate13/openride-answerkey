# E2 verdict — PSP latency vs breaker (LIVE RUN)
Observed: 25 capture attempts @ PSP 2500–3500ms, caller budget 5000ms.
22×200 (slow-but-successful), 3×502 (budget/mocking variance), breaker CLOSED
(fail ratio 12% < 50% threshold). Zero double-captures (M-2: unique ledger ref).
Wall time 202s for the batch — degraded but stable, no cascade.
Hypothesis CONFIRMED with nuance: breaker correctly did NOT open (failure ratio
below threshold); degradation surfaced as latency not errors.
Decision: payment budget stays 5s; alert on p95 capture duration instead of
breaker state alone (burn rules already cover).
