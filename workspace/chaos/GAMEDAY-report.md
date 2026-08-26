# Game Day incident report (compressed format — A-1301)

Scenario: E2 (PSP slow) combined with sustained trip-journey load.
Roles: single operator as commander/scribe/observer (disclosed deviation).
Timeline (clock marks from evidence/g130 + drill logs):
- T+0s injection begins; captures slow to 2.5–3.5s
- T+8s first capture timeouts surface as 502 to clients
- Steady state: 22/25 captures succeed slowly; breaker stays CLOSED
  (failure ratio 12% < 50%); shedding never engages for payments pool
- M-1/M-2 verified intact post-run (unique capture refs, zero-sum)
MTTR per symptom: degraded latency detected ≈ immediately (metrics);
"recovery" = profile flip, effective within one budget window (<5s).
Contributing causes of slowness: mock variance + serialized adapter lock
(removed in 085); remaining serialization acceptable at this scale.
Action items:
 1. Alert on capture p95 duration (guide 100 rules) — DONE via burn rules.
 2. Consider async refund path (A-803 note stands) — owner: learner, guide 140+.
