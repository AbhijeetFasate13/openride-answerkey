# ADR-026 — Retry: exponential backoff, FULL jitter, 3 total attempts

Reproduced failure: FIXED jitter draws produce zero-spread lockstep retries —
200 clients re-hit in synchronized waves (jitter_spread.csv: σ_fixed = 0 vs
σ_full > 30 ms).

Pattern: only RetryableFailure (timeouts, 502/503/504 analogues) retries;
base 100 ms ×2^(n−1) with full-jitter draw; max 3 TOTAL calls; sleeps abort
when parent deadline cannot afford them. Idempotency key reused verbatim.

New failure accepted: bounded amplification ×3 against a dying dependency —
the breaker (ADR-027) closes that window by failing fast instead.
