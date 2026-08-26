# Guide 130 — Chaos & Game Day

> **Status:** ready
> **Est. effort:** 12–15 hours
> **Prerequisites:** guides 110, 120

---

## 1. Goal & the forcing problem

**Goal:** a Chaos Mesh experiment matrix run against the system *under real load*,
every experiment preceded by a written hypothesis; ending in a facilitated game day
and a published incident report with measured MTTR.

**The forcing problem:** your runbooks, probe timeouts, retry policies, and recovery
assumptions are all *fiction* until reality edits them. Teams that never inject
failure discover their MTTR during the actual incident — the most expensive possible
moment. Three specific delusions this guide destroys:

1. **"Kubernetes restarts it, so we're resilient"** — restarted ≠ recovered: warm-up
   time, cache cold-start, and Kafka rebalances can breach SLOs *during* "successful"
   self-healing. Only measurement under load reveals this.
2. **"Our timeouts are fine"** — timeout values chosen by intuition (30s? 5s?)
   instead of derived from dependency latency data. Wrong timeouts turn hiccups into
   cascades.
3. **"We know our MTTR"** — nobody does, until a stopwatch runs during a game day
   with a designated incident commander and no cheating.

**Before you build, answer in writing:**
- What distinguishes a chaos *experiment* from random breakage? (hypothesis, steady
  state, blast radius, abort condition)
- Which of your invariants would you bet fails first under packet loss? Why?
- What is the difference between MTTR and MTTF, and which does chaos measure?

## 2. Research topics

Start from [`references/15-chaos-engineering.md`](../references/15-chaos-engineering.md):

- Principles of chaos — *steady-state metrics, hypothesis-first, minimal blast radius*
- Experiment design — *one variable at a time; abort conditions written BEFORE injection*
- Chaos Mesh experiment types — *pod-kill, network delay/loss, CPU/memory stress, clock skew*
- Game day facilitation — *roles (commander, comms, observers), timeline discipline*
- Blameless postmortems — *contributing-causes analysis vs blame; action items that ship*
- MTTR/MTTD/MTTF — *definitions you'll measure, not recite*

## 3. Contracts (fixed)

### Experiment matrix (each run under ≥50% load from the guide 110 rig)

| # | Experiment | Hypothesis template (fill BEFORE run) |
|---|---|---|
| E1 | Kill each service's pods (rolling + hard) | "SLOs hold; recovery ≤ Ns because <mechanism>" |
| E2 | Network delay +200ms±50ms jitter to PSP | "Breaker opens within Xs; payments degrade per shedding contract; zero double-captures (M-2)" |
| E3 | 5% packet loss app↔Postgres | "Retries absorb; no lost writes; T-* invariants hold" |
| E4 | CPU stress 80% on dispatch for 10m | "Shedding engages P2-first; match SLA degrades gracefully per contract" |
| E5 | Memory pressure on location gateway | "No OOM cascade; gateway sheds connections per policy" |
| E6 | Node drain (voluntary disruption) | "PDB holds; SLOs hold during drain" |
| E7 | Kafka broker unavailability 5m | "Producers buffer per config; outbox relay lag alerts fire; zero loss after recovery (E-3)" |
| E8 | Redis flush mid-run | "Hot state rebuilds; nearby fails closed; availability flips survive (Postgres truth)" |

### Required artifacts per experiment

1. Hypothesis (pre-registered, in `chaos/EXNN-*.md`) — mechanism, expected behavior,
   abort condition, blast radius (which consumers of failure are protected)
2. Observed timeline (metrics screenshots: the moment of injection → detection →
   recovery, with clock marks)
3. Verdict: hypothesis confirmed/refuted + the decision that follows (change probe
   X, resize pool Y, fix retry Z — each becomes a tracked action item)

### Game day (capstone)

- Scripted scenario combining E2+E4 (PSP slow + dispatch stress) announced 5 min
  prior, run ~45 min under load
- Roles: incident commander (you), comms scribe, metrics observer
- Deliverable: incident report — timeline, MTTR per symptom, contributing causes,
  action items with owners (you) and due guides

## 4. Build tasks

1. Chaos Mesh installed into ministack; experiment manifests per matrix row in
   `chaos/`.
2. Run E1–E8 individually: hypothesis file FIRST, then inject, then verdict file.
   No experiment without its pre-registered hypothesis (self-enforced rule).
3. For every refuted hypothesis: implement the fix, re-run the experiment, record
   the delta. A refutation that doesn't change the system was wasted.
4. Derive probe timeout values from measured dependency p99s (guide 100/110 data);
   update Helm values; cite data in the change.
5. Game day execution per contract.
6. Incident report published; action items filed as issues/tasks with guide targets.
7. Update `docs/runbooks/` with one runbook per service: symptoms → diagnosis path →
   mitigation → escalation. Written from what the experiments taught you, not what
   you assumed.

**Out of scope:** cross-cluster chaos, security chaos (game day for another life),
automated continuous chaos (note as future work).

## 5. Acceptance gates

- [ ] 8 experiments, each with pre-registered hypothesis + observed timeline + verdict
- [ ] ≥3 hypotheses refuted and FIXED with re-run evidence (if fewer — your hypotheses
      were too timid; add harder ones until reality wins 3 times)
- [ ] Probe timeouts re-derived from data (before/after values cited)
- [ ] Game day executed; incident report published with measured MTTR per symptom
- [ ] Runbooks exist for every service, grounded in experiment evidence
- [ ] All invariants re-proven post-campaign (full chaos suite from 070/080 green)
- [ ] ADRs: *probe timeout derivation*, *shedding thresholds revisited*, *any
      architecture change the game day forced*

## 6. AI guardrails

**Permitted:** "Here's my E2 timeline — does my breaker behavior match my
hypothesis?" · "Review my incident report for missing contributing-cause analysis."
**Banned:** "Write my hypotheses" (they're predictions — outsourcing them defeats
the test) · "Generate the incident report."

## 7. Exit checklist

- [ ] All gates checked
- [ ] ADRs filed
- [ ] Journal: the belief the game day destroyed most thoroughly
- [ ] Compared with `main`
