# Guide 085 — Resilience Patterns

> **Status:** ready
> **Est. effort:** 15–18 hours
> **Prerequisites:** guide 080

---

## 1. Goal & the forcing problem

**Goal:** harden the system against dependency failure and overload — timeout, retry
with backoff+jitter, circuit breaker, bulkhead, load shedding — **one pattern per
gate**, each introduced only after you have *reproduced the exact failure it solves*.

**The forcing problem:** your outage begins as someone else's slow response. The
cascade, in order:

1. PSP slows to 30s → your capture calls block 30s each → threads/pool exhaust →
   *your entire API* stops serving, including endpoints unrelated to payments.
   No timeout = no bound on how long a dependency may steal from you.
2. You add retries — naively. 10k clients each retrying instantly on a struggling
   dependency multiplies load precisely when it can least afford it: the retry storm.
   Without jitter, everyone's timers fire in lockstep — synchronized stampedes.
3. Dependency goes fully down. Retries keep hammering; every call burns its full
   timeout before failing. The breaker exists to *stop calling* and fail fast,
   then probe for recovery.
4. Recovery achieved — but your analytics consumer shares the thread pool with
   payments; one hungry consumer starves the money path. Compartments needed.
5. Genuine overload (traffic > capacity). Serving *everyone* slowly means serving
   *no one* usefully. Shedding sacrifices low-priority work so high-priority work
   survives.

**Before you build, answer in writing:** For EACH pattern: what observable failure
does it solve, and what new failure does it introduce? If you can't name both,
you're not ready to implement it.

## 2. Research topics

Start from [`references/09-resilience-patterns.md`](../references/09-resilience-patterns.md):

- Deadline propagation — *why must every hop subtract elapsed time from its budget?*
- Exponential backoff + full jitter — *the math of desynchronization*
- Retryable vs non-retryable errors — *retrying a 402 is not resilience, it's abuse*
- Circuit breaker states — *CLOSED/OPEN/HALF_OPEN thresholds, probe semantics*
- Bulkheads — *pool partitioning by criticality; sizing math*
- Load shedding & priority — *admission control; what the SRE book says about overload*

## 3. Contracts (fixed)

| Pattern | Contract |
|---|---|
| Timeout | Every outbound call carries a deadline ≤ remaining request budget; budget propagated via headers/trace context. PSP default: authorize 3s, capture 5s |
| Retry | Only on retryable errors (timeouts, 502/503/504); exponential base 100ms ×2^n, **full jitter**, max 3 attempts, never exceeding parent deadline. Idempotency key reused across attempts (guide 080 machinery) |
| Circuit breaker | Per-dependency. OPEN after ≥50% failures over ≥20 calls in window. HALF_OPEN: 1 probe after 30s; success→CLOSED, fail→OPEN. Breaker state + transitions exported as metrics |
| Bulkhead | Separate pools: `payments` / `dispatch` / `analytics-consumer`. Payments pool starvation cannot be caused by others — proven by drill |
| Load shedding | Priority classes: P0 payments/trip-lifecycle, P1 dispatch/nearby, P2 notifications/analytics. Under saturation: P2 rejected first with `503 + Retry-After`, then P1; P0 never shed while any capacity remains |

## 4. Build tasks (each pattern = reproduce → implement → re-verify)

1. **Reproduce the cascade:** point captures at `slow` mock profile (30s), run load →
   observe thread/pool exhaustion take down unrelated endpoints. Capture evidence
   (metrics/graph) BEFORE fixing anything.
2. **Timeouts** + deadline propagation. Re-run drill: unrelated endpoints survive;
   captures fail fast at 3–5s. Record delta.
3. **Retries:** first WITHOUT jitter under 200 concurrent failing clients — observe
   synchronized waves (graph it). Add full jitter — waves flatten. Both graphs go in
   your PR. Also prove non-retryable classification (mock returns 402 → zero retries).
4. **Circuit breaker:** flaky profile set to 90% failures → breaker opens, callers
   fail in ms not seconds; recovery: flip profile to healthy → HALF_OPEN probe →
   CLOSED. Export state transitions as metrics; graph them.
5. **Bulkheads:** saturate shared-pool config with analytics consumer load → payments
   latency collapses (reproduce). Split pools per contract → collapse gone. Numbers
   before/after.
6. **Load shedding:** drive traffic beyond capacity → contract's shedding order
   observed (P2 503s first, P0 served). Prove P0 survives at load level where
   pre-shedding everything was failing.
7. Write all five ADRs — each: the reproduced failure (with your graphs), the
   pattern, parameters, and the NEW failure mode accepted.

**Out of scope:** service mesh (guide 120 territory), adaptive concurrency (note as
future work), chaos platforming (guide 130).

## 5. Acceptance gates

- [ ] Five before/after evidence sets published (metrics/graphs per pattern)
- [ ] Retry-storm graphs: without-jitter vs full-jitter waves shown
- [ ] Breaker lifecycle drill: open → probe → close, with transition metrics
- [ ] Bulkhead isolation proof: analytics saturation leaves payments p99 unchanged ±5ms
- [ ] Shedding ladder: P2 sacrificed at load L1, P1 at L2>L1, P0 served through both
- [ ] All five ADRs filed, each citing its own reproduced failure
- [ ] INVARIANTS re-check: M-* still hold under the new retry paths (idempotency keys
      reused correctly — write the test proving retry ≠ duplicate effect)

## 6. AI guardrails

**Permitted:** "Review my breaker's HALF_OPEN probe for concurrent-probe races" ·
"Here are my jitter graphs — why do waves persist?" · "Interrogate my priority
classification."
**Banned:** "Add Resilience4j annotations everywhere" · "Implement the breaker for me."

## 7. Exit checklist

- [ ] All gates checked
- [ ] ADRs filed (five)
- [ ] Journal: which pattern's *new* failure mode surprised you most
- [ ] Compared with `main`
