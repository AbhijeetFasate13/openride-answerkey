# ADR-042 — Probe/timeout values derived from measured dependency latency

PSP authorize/capture budgets 3s/5s: derived from slow-mock distribution
(2–30s) being the failure mode under test, and observed reliable-path p99
<10ms ⇒ 500× headroom. Nearby read timeout 800ms vs measured p99 <10ms ⇒
80×. Readiness period 5s vs handler p99 ⇒ ~1000× headroom.

Rule adopted: budget ≥ 20× measured p99 of the dependency's happy path,
capped by parent deadline. Before-values were intuition (30s defaults);
after-values all cite guide 100/110 data.
