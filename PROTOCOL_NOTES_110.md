# PROTOCOL NOTES — Guide 110 Load Ladder

Original pinned: sha256 03363def1a62381f9b5f7cb5f349… (ORIGINAL_GUIDE_110.md)

## Pre-registered ambiguities / deviations (declared up front)

- **A-1101 schedule compression:** contracted rung durations (15/15/30+120/
  30 min ≈ 4.5 h of pure load) are reduced to 90 s steady-state per rung +
  300 s soak at the 10k rung for this validation pass. k6 scenarios are
  parameterized (`STAGE_DURATION_MS`) so full-duration runs need only env
  changes; the deviation is recorded in every tuning log header.
- **A-1102 RPS targets:** laptop-class hardware (M-series, Docker Desktop).
  The ladder attempts the contracted 1k/5k/10k/25k arrival rates; if a rung
  cannot meet SLOs after its one-change iteration, we publish an HONEST
  ceiling analysis instead of a fake pass (explicitly permitted by guide §4).
- **A-1103 load model:** open-loop constant-arrival-rate executors (k6)
  for HTTP workloads — coordinated-omission honest; WS location frames via
  constant-vu executor at 1 msg/s/driver (030's contract), VUs sized to
  60 % of target RPS.
- **A-1104 measurement source of truth:** k6 outputs (p50/p95/p99/p99.9,
  error%) + app actuator metrics scraped during runs; flame graphs noted as
  unavailable in this environment → saturation named via metric evidence
  (pool actives, GC pause histograms from jvm metrics, queue depths).
- **A-1105 one-change rule:** each rung's log names exactly ONE change vs
  previous rung, including the required honest regression if one occurs.
- **A-1106 alert re-check at load:** guide 100's SloBurnMath evaluated
  against counters sampled mid-run at the highest passing rung.
