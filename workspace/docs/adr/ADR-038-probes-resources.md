# ADR-038 — Probe & resource values (cite guide 110)

Readiness: /actuator/health/readiness, period 5s, fail 2 (nearby p99 ≈5ms ⇒
5s window is ~1000× headroom). Liveness: 10s period, fail 3 (only true death).
Requests: 500m CPU / 768Mi (rung-1k used <40% core, heap flat ~400Mi in soak);
limits 2 CPU / 1536Mi. All from LADDER_LOG_110, not defaults.
