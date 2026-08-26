# ANNOTATED GUIDE 085 — Resilience Patterns (validation map)

Pin: ORIGINAL_GUIDE_085.sha256 = 95629b9c…20dee6f · Notes: A-851…A-862 · Run-10 CLEAN

| Contract | Implementation | Evidence |
|---|---|---|
| Timeout+deadline | resilience/{Deadline,TimeoutExecutor}; edge mints 10 s budget; op budgets 3000/5000/5000/800 ms | cascade_failfast.csv; m85d deadline-capped 504 |
| Retry+jitter | RetryPolicy (3 attempts, base100 ×2^n, FULL/FIXED/NONE) | jitter_spread.csv σ_fixed=0 vs σ_full>20 |
| Breaker | CircuitBreaker sliding window 20@50%, open-ms 30 s→single probe; metrics | m85c lifecycle; transitions counters |
| Bulkheads | Bulkheads split/shared runtime switch; payments16/dispatch8/analytics4 q64 Abort | bulkhead_{split,shared}.csv ~0.5 s vs ~12.5 s median |
| Shedding | SheddingFilter P0/P1/P2 @48/64/80; EXEMPT shed-proof; 503+Retry-After+X-Shedded | SheddingLadderIT full ladder + recovery |

Wiring: ResilientPsp wraps adapter calls (retry∘breaker∘timeout∘bulkhead);
NearbyController on dispatch pool; adapters gained TunablePsp runtime knobs +
interruptible slow-latency; putIfAbsent idempotency memory (first-decision-wins).

Failures F-085-01…12 logged pre-fix; product defects: F-085-02 (deadline NPE),
F-085-11 (control-plane shed). Harness artifacts isolated: F-085-05 (~1 s
URLConnection phantom), F-085-03/06/07/08/10/12 calibration.

INVARIANTS re-proof: drills-g080 vs resilient build — M-1 0 violations,
M-2 ≤1 capture (+live 50-way), M-3 converged=197 stranded=0, recon 4 lies exact;
kills=20 self-halts=16 +4 covered-boundary windows (retries pass boundaries
pre-kill; attribution honest).
