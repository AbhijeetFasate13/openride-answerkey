# Guide 140 — Scale Campaign: 100k RPS

> **Status:** ready
> **Est. effort:** 20–25 hours
> **Prerequisites:** guides 110, 130

---

## 1. Goal & the forcing problem

**Goal:** climb from guide 110's 25k to 50k and then 100k+ RPS of the same realistic
mix — or publish an honest ceiling with a complete bottleneck analysis — and close
the project with the methodology report and demo that make the numbers *mean
something*.

**The forcing problem:** "we do 100k RPS" is marketing unless four questions have
answers: 100k of *what mix*? On *what hardware*? For *how long*, with what error
rate? And *what did you change* to get from 25k to here? The industry is full of
hello-world benchmarks and burst-mode bragging. The scarce artifact is the honest
one: sustained, mixed, documented, reproducible. That artifact is your capstone —
it's also, not coincidentally, the exact skill Staff+ interviews probe ("how would
you know it scales?").

The second forcing problem: at this scale, *your laptop is the system under test*.
CPU contention between load generator and system invalidates results; disk I/O and
memory bandwidth become the bottleneck while your code is innocent. Recognizing and
documenting the harness ceiling is a *pass condition*, not a failure.

**Before you build, answer in writing:**
- Which component do you PREDICT saturates first between 25k and 50k, and why?
  (You'll be graded on this prediction by reality.)
- What does scale-out vs scale-up buy at each tier of your system — and where is
  the shared-nothing boundary actually violated?
- What would a cloud deployment change about your numbers — honestly?

## 2. Research topics

Start from [`references/13-load-testing-perf.md`](../references/13-load-testing-perf.md),
[`references/10-distributed-systems.md`](../references/10-distributed-systems.md):

- Universal Scalability Law — *why throughput curves bend BACK; contention vs
  coherence terms*
- Partitioning for scale — *which of your components share nothing, and which
  secretly share (a pool, a disk, a lock)*
- Load-generation scaling — *when the generator is the bottleneck; distributing k6*
- Benchmark report anatomy — *how public benchmarks earn or lose trust*
- Cost-of-truth — *what a managed-cloud run would cost, roughly, and what it would
  change (ADR material even if you never run it)*

## 3. Contracts (fixed)

### Campaign structure

| Phase | Target | Requirement |
|---|---|---|
| Scale-out | 50k RPS | same mix (guide 110 contract); ≥30 min sustained; SLOs met |
| The climb | 100k+ RPS | ≥30 min sustained; SLOs met — **or** documented ceiling |
| Soak | 30k for 4h | zero leaks, stable p99, error budget not consumed |

### Final methodology report (format fixed — publish in repo `docs/` + README)

```
1. System under test: git sha, topology diagram (actual pods/replicas), dataset size
2. Hardware: every machine's CPU/RAM/disk/network; generator placement (separate!)
3. Traffic mix: the guide 110 table, achieved rates per workload
4. Methodology: open-loop, warmup excluded, duration, measurement tool + version
5. Results: RPS / p50/p95/p99/p99.9 / error% — per endpoint class AND aggregate
6. Resource utilization at steady state: per service CPU/mem, DB, Redis, Kafka
7. The climb log: every change from 25k→100k with measured before/after deltas
8. Ceiling analysis (if applicable): saturating component, evidence, scale-out math
9. Invariants under load: M-*/T-*/E-* suite green at peak (this is the differentiator)
10. Threats to validity: what your numbers do NOT claim
```

### Demo video (2–4 min, embedded in README)

Architecture diagram → live dashboard under load → one chaos injection mid-run →
recovery → the numbers table. Script it; don't improvise.

## 4. Build tasks

1. Prediction ADR FIRST: name the 25k→50k saturation point + mechanism. Sealed
   before climbing (commit before you run).
2. Separate the harness: load generators on their own machine/container budget;
   verify generator CPU < 70% at target load or your numbers are void.
3. Climb to 50k: apply guide 110 discipline — one change per iteration, USE+flame
   evidence, tuning log per iteration. Expect: connection-tier limits (fd/kernel
   somaxconn), Redis pipeline batching, Kafka batch sizing, GC pause targets.
4. Check prediction ADR against reality; write the verdict honestly.
5. The climb to 100k: scale-out where shared-nothing permits (more pods, more
   partitions); document every place shared-nothing is violated (a pool? a disk?
   an H3 hot cell? a Postgres primary?).
6. If ceiling: full analysis — component, evidence chain, what N more machines buys
   (USL math), what architectural change removes the ceiling. This is a legitimate
   excellent outcome.
7. Soak at 30k/4h: heap slopes, fd counts, outbox size, Redis memory — all flat.
8. Full invariant suite at peak load (the chaos suite from 070/080 running during
   the 100k run — money correctness at speed is the whole point of this project).
9. Write the methodology report per contract. Red-team it yourself: which claim is
   weakest? Strengthen or caveat it.
10. Record the demo video; embed in README with the results table.

**Out of scope:** actual cloud deployment (ADR: cost + expected-delta analysis only),
multi-region (future), tuning the load tool itself beyond validity requirements.

## 5. Acceptance gates

- [ ] 50k sustained ≥30 min, SLOs met, tuning log complete
- [ ] 100k+ sustained ≥30 min — OR ceiling analysis meeting the contract in full
- [ ] Prediction ADR graded by reality (verdict published either way)
- [ ] Soak: 4h @ 30k with flat everything (graphs)
- [ ] **Invariants green at peak load** — the money suite ran during the campaign
- [ ] Methodology report published in contracted format; threats-to-visibility honest
- [ ] Demo video live in README
- [ ] ADRs: *prediction & verdict*, *scale-out decisions & shared-nothing violations*,
      *harness ceiling (if hit)*, *cloud cost/delta analysis*

## 6. AI guardrails

**Permitted:** "Interrogate my ceiling analysis — what am I attributing to the code
that's actually the harness?" · "Review my USL math for the scale-out claim."
**Banned:** "Tune my kernel for me" · "Write my methodology report."

## 7. Exit checklist

- [ ] All gates checked
- [ ] ADRs filed; prediction graded
- [ ] README updated: scorecard table (RPS, p99, MTTR from 130, invariant status)
- [ ] Final retrospective ADR: the five lessons you'd tattoo on a junior's wall
- [ ] Portfolio pass: every guide's numbers cross-linked; the repo now tells one
      continuous, evidenced story from `docker compose up` to 100k RPS
