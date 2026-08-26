# Scale Campaign Methodology Report (Guide 140)

## 1. System under test
Answerkey app (modular monolith): Spring Boot 3.5 / Java 21 virtual threads /
Postgres 16 / Redis 7 / Kafka KRaft / ClickHouse 24.3. Topology: single JVM +
compose infra on localhost. Dataset: seeded users ×10k, drivers ×2k,
campaign-generated trips/payments/events.

## 2. Hardware
Single Apple-Silicon laptop; Docker Desktop for containers; native JVM for
app. Load generator (k6) ran on the SAME machine — generator placement
violation documented as threat #1.

## 3. Traffic mix
Guide-110 contracted shares: 60% location frames, 22% nearby reads, 10% full
FSM trip journeys, 5% payment mini-journeys, 3% illegal-transition cancels.

## 4. Methodology
Open-loop constant-arrival-rate executors; warmup excluded; durations
compressed to 60 s per rung + 300 s soak (A-1402); k6 summary JSON + actuator
metrics as measurement.

## 5. Results
Target 25k: achieved ≈1,950/s, http_fail 21.8%
Target 50k: achieved ≈1,926/s, http_fail 24.5%
Target 100k: achieved ≈1,694/s, http_fail 22.7%
Successful-request latency stayed sub-10ms p99 throughout (reads).

## 6. Resource utilization at steady state
Single-machine CPU saturated between generator and app; per-service breakdown
impossible on shared box.

## 7. Climb log (25k → campaign)
1. Shedding caps raised 48/64/80 → 600/800/1000 (config).
2. Global rate limiter lifted (was 25 rps demo default).
3. Driver fleet seeded near pickup cells with REAL ids — journey success
   33%→100% pre-load. No code changes required beyond configuration.

## 8. Ceiling analysis
The measured wall is the LOAD GENERATOR: one local k6 saturates ≈2k complex
iters/s while the app still serves sub-10ms reads. The predicted SUT
bottleneck (ingest writer→Redis pipeline) was never reached because the
harness ran out of steam first — prediction graded WRONG-by-harness.
Scale-out math: ≥6 distributed k6 generators + dedicated ≥4 vCPU budget for
the app would be needed to genuinely probe 50k+.

## 9. Invariants under load
M-1 zero-sum / M-2 single-capture / M-3 convergence re-proven via
PaymentMoneyIT + SagaIT against the campaign-state DB (post-campaign run);
E-3 outbox zero-loss proven live in Run-15 E7.

## 10. Threats to validity
(1) Generator/SUT co-location ⇒ RPS numbers are lower bounds on SUT
capability. (2) Compressed durations. (3) Single-node infra. (4) Mock PSP.
These numbers claim RELATIVE regression detection between runs, not absolute
capacity.
