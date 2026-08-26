# Guide 110 — Load Ladder

> **Status:** ready
> **Est. effort:** 20–25 hours
> **Prerequisites:** guides 030, 080, 100

---

## 1. Goal & the forcing problem

**Goal:** climb a realistic-mix load ladder — 1k → 5k → 10k → 25k RPS sustained —
publishing an honest tuning log at every rung: what was slow, what you changed, what
it measurably improved.

**The forcing problem:** "my service does 50k RPS" is meaningless without four
things: a *realistic traffic mix* (a `/healthz` benchmark is a tautology), *duration*
(10-second bursts hide GC death spirals and slow leaks), *honesty about coordinated
omission* (closed-loop load tools stop measuring exactly when latency explodes — the
most important data disappears first), and a *tuning log* (numbers without the story
of what changed between them are trivia). This guide installs the discipline: no
rung counts until its numbers are published with its methodology.

**Before you build, answer in writing:**
- Why can a closed-loop load tool report p99=50ms while real users see seconds?
- What's your system's theoretical throughput ceiling (Little's Law applied to your
  slowest stage)? Show the math before running anything.
- What is saturation telling you when CPU is 40% but p99 triples?

## 2. Research topics

Start from [`references/13-load-testing-perf.md`](../references/13-load-testing-perf.md)
and [`references/01-java-jvm-concurrency.md`](../references/01-java-jvm-concurrency.md):

- Open vs closed load models — *arrival-rate driven vs VU-driven; which models reality*
- Coordinated omission — *why your percentiles lie under burst; how open-loop fixes it*
- Little's Law — *concurrency = throughput × latency; capacity math per tier*
- JVM tuning levers — *heap sizing, GC choice & pause targets, pool sizes as
  connected system, not dials in isolation*
- Flame graph reading — *self-time vs total-time; finding the p99 contributor*
- Soak testing — *leak detection over hours, not minutes*

## 3. Contracts (fixed)

### Traffic mix (every rung — realistic marketplace shape)

| Workload | Share | Notes |
|---|---|---|
| Driver location frames | 60% | WS ingest, 1 msg/s/driver |
| Profile/nearby reads | 22% | cached + uncached paths both hit |
| Trip lifecycle actions | 10% | full REQUESTED→COMPLETED journeys |
| Payment authorize/capture | 5% | flaky profile OFF (resilience tested separately) |
| Cancellations/expiry | 3% | incl. illegal-transition attempts |

### Ladder rungs & pass criteria (per rung)

| Rung | Duration steady-state | Pass |
|---|---|---|
| 1k | 15 min | all SLOs met (guide 100 targets) |
| 5k | 15 min | SLOs met |
| 10k | 30 min + 2h soak | SLOs met; soak heap flat |
| 25k | 30 min | SLOs met or ceiling documented w/ bottleneck analysis |

### Published record per rung (the tuning-log format — fixed)

```
Rung: <N> RPS          Date: <date>          Build: <git sha>
Result:  RPS achieved / p50 / p95 / p99 / p99.9 / error%
Resources: CPU% per service · heap & GC pause histogram · DB conns · Redis lat
           · Kafka lag · queue depths · fd counts
Saturation point: <component that bound first>
Change since last rung: <one thing>   Effect: <+/- measured>
Next bottleneck hypothesis: <component + evidence>
```

Rules: one change per rung (or you learn nothing); warmup excluded from numbers;
open-loop measurement for arrival workloads; hardware documented once, reused.

## 4. Build tasks

1. k6 scenarios implementing the contracted mix (open-model arrivals where possible;
   WS via k6 or companion rig from guide 030).
2. Baseline rung 1k — everything should pass; if not, fix before climbing.
   Publish first tuning log.
3. Climb to 5k. Expect the first real bottleneck (candidates from experience:
   connection pool, Redis pipeline serialization, GC). Diagnose with flame graphs +
   USE dashboards BEFORE touching code.
4. One change per iteration until 5k passes cleanly. Log every iteration, including
   failed attempts (negative results are results).
5. 10k + the 2-hour soak. Watch: heap slope, fd growth, outbox table size,
   Redis memory. Fix leaks; document each.
6. 25k attempt. If a hard ceiling appears (laptop CPU/IO is legitimate): STOP,
   publish the ceiling analysis — which component saturates, evidence, what scale-out
   would buy. An honest ceiling beats a dishonest pass.
7. Re-run guide 100's alert drill at 10k — alerts still meaningful under load?
8. Update ADR-001's performance assumptions with reality.

**Out of scope:** multi-host load generation, cloud bursting (that's a campaign for
140), chaos during runs (130).

## 5. Acceptance gates

- [ ] Four tuning logs published in contracted format (or honest ceiling analysis at 25k)
- [ ] 10k sustained ≥30min meeting SLOs; 2h soak with flat heap (graphs embedded)
- [ ] Every rung names its saturation point WITH evidence (flame graph or metric)
- [ ] At least three one-change iterations documented with measured deltas
      (including at least one change that made things worse — find one honestly)
- [ ] Little's Law capacity math shown pre-climb; compared against observed ceilings
- [ ] Alerts verified meaningful at load
- [ ] ADRs: *dominant bottleneck found & fixed*, *GC configuration chosen with pause
      data*, *load methodology (models, durations, exclusions)*

## 6. AI guardrails

**Permitted:** "Here's my flame graph at 10k — walk me through reading it." ·
"Interrogate my Little's Law assumptions." · "Why did increasing my pool size make
p99 worse?"
**Banned:** "Tune my JVM settings" · "Write my k6 scenarios."

## 7. Exit checklist

- [ ] All gates checked
- [ ] ADRs filed
- [ ] Journal: the single biggest misconception the ladder corrected
- [ ] Compared with `main` — has main kept up with your ladder? (It will in 140.)
